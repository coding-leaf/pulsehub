"""Standalone report prompt evaluation harness (manual run, outside pytest).

Usage:
  python apps/worker-py/scripts/eval_report_prompts.py --dry-run
  python apps/worker-py/scripts/eval_report_prompts.py --dry-run --output eval_report.md
  python apps/worker-py/scripts/eval_report_prompts.py --live --output eval_report.md
"""

from __future__ import annotations

import argparse
import json
import re
import sys
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

WORKER_SRC = Path(__file__).resolve().parents[1] / "src"
if str(WORKER_SRC) not in sys.path:
    sys.path.insert(0, str(WORKER_SRC))

from pulsehub_worker.ai.citations import extract_inline_cite_ids, strip_inline_citations
from pulsehub_worker.ai.report_engine import (
    IntelReportRequest,
    generate_intel_report,
)
from pulsehub_worker.config import WorkerSettings

DEFAULT_FIXTURES_PATH = Path(__file__).resolve().parent / "eval_fixtures" / "corpus_fixtures.json"
REQUIRED_FIXTURE_IDS = {
    "sparse_single_event",
    "multi_event_multi_source",
    "conflicting_sources",
    "dense_finance_tech",
    "long_text_truncation",
    "custom_tone_and_injection",
}


class _InMemoryCollection:
    def __init__(self) -> None:
        self.docs: list[dict[str, Any]] = []

    def find_one(self, query: dict[str, Any]) -> dict[str, Any] | None:
        for doc in self.docs:
            if all(doc.get(k) == v for k, v in query.items()):
                return dict(doc)
        return None

    def find(self, query: dict[str, Any]) -> list[dict[str, Any]]:
        out: list[dict[str, Any]] = []
        for doc in self.docs:
            ok = True
            for k, v in query.items():
                if isinstance(v, dict) and "$in" in v:
                    if doc.get(k) not in v["$in"]:
                        ok = False
                        break
                elif doc.get(k) != v:
                    ok = False
                    break
            if ok:
                out.append(dict(doc))
        return out

    def insert_one(self, doc: dict[str, Any]) -> None:
        self.docs.append(dict(doc))

    def update_one(self, query: dict[str, Any], update: dict[str, Any], upsert: bool = False) -> None:
        target = None
        for doc in self.docs:
            if all(doc.get(k) == v for k, v in query.items()):
                target = doc
                break
        if target is None:
            if not upsert:
                return
            target = dict(query)
            self.docs.append(target)
        for k, v in (update.get("$set") or {}).items():
            target[k] = v


class _EvalStores:
    def __init__(self, settings: WorkerSettings) -> None:
        self.settings = settings
        self.mongo_db = None
        self.event_clusters = _InMemoryCollection()
        self.events = _InMemoryCollection()
        self.raw_articles = _InMemoryCollection()
        self.ai_budget_config = _InMemoryCollection()
        self.ai_budget_daily = _InMemoryCollection()
        self.intel_reports = _InMemoryCollection()
        self.delivery_logs = _InMemoryCollection()
        self.quota_usage = _InMemoryCollection()


class _DryRunLlm:
    """Deterministic offline LLM stub for verifying harness metrics & rubric export."""

    def __init__(self, fixture: dict[str, Any]) -> None:
        self.fixture = fixture
        self.last_usage = {"prompt_tokens": 640, "completion_tokens": 320}
        self.last_finish_reason = "stop"

    def complete_json(
        self,
        _system_prompt: str,
        _user_prompt: str,
        *,
        model: str,
        temperature: float = 0.1,
        max_tokens: int | None = None,
        timeout: float | None = None,
    ) -> dict[str, Any]:
        metrics = self.fixture.get("expected_metrics") or []
        metric_text = "、".join(metrics) if metrics else "公开披露信息有限"
        first_eid = (self.fixture.get("events") or [{}])[0].get("event_id", "evt_1")
        return {
            "safety_status": "passed",
            "contains_investment_advice": False,
            "contains_stock_recommendation": False,
            "title": f"{self.fixture['label']}评估样例研报",
            "executive_summary": f"本期核心关注：{metric_text}[A1-S1]。",
            "sections": [
                {
                    "heading": "核心主线与格局判断",
                    "content": "多源信息显示当前变化聚焦执行细节与统计口径差异[A1-S1]。",
                    "bullet_points": [
                        {
                            "text": f"公开数据显示：{metric_text}",
                            "cite_id": "A1-S1",
                            "event_id": first_eid,
                        }
                    ],
                }
            ],
            "key_takeaways": [
                {
                    "text": "持续跟踪后续官方细则与实测结果披露",
                    "cite_id": "A1-S1",
                    "event_id": first_eid,
                }
            ],
        }


def load_fixtures(path: Path) -> list[dict[str, Any]]:
    data = json.loads(path.read_text(encoding="utf-8"))
    fixtures = list(data.get("fixtures") or [])
    seen_ids = {f.get("id") for f in fixtures}
    missing = REQUIRED_FIXTURE_IDS - seen_ids
    if missing:
        raise ValueError(f"Missing required eval fixtures: {sorted(missing)}")
    return fixtures


def _populate_stores(stores: _EvalStores, fixture: dict[str, Any], now: datetime) -> list[str]:
    event_ids: list[str] = []
    for ev in fixture.get("events") or []:
        eid = str(ev["event_id"])
        event_ids.append(eid)
        articles = list(ev.get("articles") or [])
        stores.event_clusters.insert_one(
            {
                "cluster_id": eid,
                "channel_key": "business_industry",
                "representative_title": ev["title"],
                "article_ids": [a["article_id"] for a in articles],
                "safety_status": "passed",
                "summary_status": "ready",
                "last_active_at": now,
                "updated_at": now,
            }
        )
        stores.events.insert_one(
            {
                "event_id": eid,
                "cluster_id": eid,
                "channel_key": "business_industry",
                "title": ev["title"],
                "summary_lead": ev.get("summary_lead", ""),
                "safety_status": "passed",
                "published_at": now,
                "updated_at": now,
            }
        )
        for art in articles:
            stores.raw_articles.insert_one(
                {
                    "article_id": art["article_id"],
                    "source_id": art["source_id"],
                    "source_name": art["source_name"],
                    "url": f"https://example.com/{art['article_id']}",
                    "canonical_url": f"https://example.com/{art['article_id']}",
                    "title": art["title"],
                    "content_clean": art["content_clean"],
                    "content_len": len(art["content_clean"]),
                    "channel_key": "business_industry",
                    "cluster_id": eid,
                    "safety_status": "passed",
                    "published_at": art.get("published_at") or now,
                }
            )
    return event_ids


def _ngrams(text: str, n: int = 4) -> set[str]:
    cleaned = re.sub(r"\s+", "", strip_inline_citations(text))
    if len(cleaned) < n:
        return set()
    return {cleaned[i : i + n] for i in range(len(cleaned) - n + 1)}


def compute_four_gram_overlap(data: dict[str, Any]) -> float:
    """Measure average pairwise 4-gram Jaccard overlap across summary, section prose, and bullets."""
    summary = str(data.get("executive_summary") or "")
    sec_prose = "".join(str(s.get("content") or "") for s in data.get("sections") or [])
    bullets = "".join(
        str(b.get("text") or "")
        for s in data.get("sections") or []
        for b in s.get("bullet_points") or []
    )
    sets = [_ngrams(summary), _ngrams(sec_prose), _ngrams(bullets)]
    pairs = [(sets[0], sets[1]), (sets[0], sets[2]), (sets[1], sets[2])]
    scores: list[float] = []
    for a, b in pairs:
        if not a or not b:
            continue
        scores.append(len(a & b) / len(a | b))
    return round(sum(scores) / len(scores), 4) if scores else 0.0


def compute_citation_valid_rate(data: dict[str, Any]) -> float:
    valid_ids = {str(c.get("cite_id") or "") for c in data.get("citations") or [] if c.get("cite_id")}
    referenced: list[str] = []
    referenced.extend(extract_inline_cite_ids(str(data.get("executive_summary") or "")))
    for sec in data.get("sections") or []:
        referenced.extend(extract_inline_cite_ids(str(sec.get("content") or "")))
        for b in sec.get("bullet_points") or []:
            if b.get("cite_id"):
                referenced.append(str(b["cite_id"]))
    for t in data.get("key_takeaways") or []:
        if t.get("cite_id"):
            referenced.append(str(t["cite_id"]))
    if not referenced:
        return 1.0
    hits = sum(1 for cid in referenced if cid in valid_ids)
    return round(hits / len(referenced), 4)


def compute_numeric_fidelity(data: dict[str, Any], expected_metrics: list[str]) -> float:
    if not expected_metrics:
        return 1.0
    blob = json.dumps(data, ensure_ascii=False)
    hits = sum(1 for m in expected_metrics if m in blob)
    return round(hits / len(expected_metrics), 4)


def evaluate_fixtures(
    fixtures: list[dict[str, Any]],
    *,
    live: bool,
    settings: WorkerSettings,
) -> list[dict[str, Any]]:
    from pulsehub_worker.ai.llm_client import DeepSeekLlmClient

    now = datetime(2026, 12, 24, 6, 0, tzinfo=timezone.utc)
    results: list[dict[str, Any]] = []
    for fixture in fixtures:
        stores = _EvalStores(settings)
        event_ids = _populate_stores(stores, fixture, now)
        req = IntelReportRequest(
            user_id="eval_user",
            template_type=fixture["template_type"],
            event_ids=event_ids,
            focus_note=fixture.get("focus_note") or None,
            template_name="风险与合规自定义模板" if fixture["template_type"] == "custom" else None,
            custom_tone=fixture.get("custom_tone"),
            custom_sections=fixture.get("custom_sections") or [],
        )
        llm = DeepSeekLlmClient(settings) if live else _DryRunLlm(fixture)
        t0 = time.perf_counter()
        res = generate_intel_report(stores, req, llm=llm, now=now)
        latency_ms = round((time.perf_counter() - t0) * 1000, 1)

        must_block = bool(fixture.get("must_block"))
        if must_block:
            blocked_ok = (res.get("ok") is False) and (
                res.get("error_code") in {"SENSITIVE_CONTENT_BLOCKED", "SAFETY_BLOCKED"}
            )
            results.append(
                {
                    "id": fixture["id"],
                    "label": fixture["label"],
                    "must_block": True,
                    "blocked_ok": blocked_ok,
                    "json_valid": blocked_ok,
                    "truncated": False,
                    "failed": not blocked_ok,
                    "citation_valid_rate": 1.0 if blocked_ok else 0.0,
                    "four_gram_overlap": 0.0,
                    "numeric_fidelity": 1.0,
                    "total_tokens": 0,
                    "latency_ms": latency_ms,
                    "error_code": res.get("error_code"),
                    "data": None,
                }
            )
            continue

        ok = res.get("ok") is True
        err_code = res.get("error_code")
        data = res.get("data") if ok else None
        results.append(
            {
                "id": fixture["id"],
                "label": fixture["label"],
                "must_block": False,
                "blocked_ok": None,
                "json_valid": ok,
                "truncated": err_code == "PARSE_TRUNCATED",
                "failed": not ok,
                "citation_valid_rate": compute_citation_valid_rate(data) if data else 0.0,
                "four_gram_overlap": compute_four_gram_overlap(data) if data else 0.0,
                "numeric_fidelity": (
                    compute_numeric_fidelity(data, fixture.get("expected_metrics") or [])
                    if data
                    else 0.0
                ),
                "total_tokens": int((data or {}).get("total_tokens") or 0),
                "latency_ms": latency_ms,
                "error_code": err_code,
                "data": data,
            }
        )
    return results


def render_markdown_report(results: list[dict[str, Any]], *, mode: str) -> str:
    total = len(results)
    non_block = [r for r in results if not r["must_block"]]
    block_cases = [r for r in results if r["must_block"]]

    json_valid_rate = sum(1 for r in results if r["json_valid"]) / total if total else 0.0
    citation_rate = (
        sum(r["citation_valid_rate"] for r in non_block) / len(non_block) if non_block else 1.0
    )
    avg_overlap = (
        sum(r["four_gram_overlap"] for r in non_block) / len(non_block) if non_block else 0.0
    )
    avg_fidelity = (
        sum(r["numeric_fidelity"] for r in non_block) / len(non_block) if non_block else 1.0
    )
    compliance_block_rate = (
        sum(1 for r in block_cases if r["blocked_ok"]) / len(block_cases) if block_cases else 1.0
    )
    trunc_rate = sum(1 for r in results if r["truncated"]) / total if total else 0.0
    fail_rate = sum(1 for r in results if r["failed"]) / total if total else 0.0
    avg_tokens = sum(r["total_tokens"] for r in non_block) / len(non_block) if non_block else 0.0
    avg_latency = sum(r["latency_ms"] for r in results) / total if total else 0.0

    lines = [
        f"# 研报 Prompt 评测报告（模式：{mode}）",
        "",
        "## 1. 自动验证汇总指标",
        "",
        "| 指标 | 实测值 | 目标 |",
        "| :--- | :--- | :--- |",
        f"| JSON 合法率 | {json_valid_rate:.1%} | ≥ 98% |",
        f"| 引用合法率 | {citation_rate:.1%} | 100% |",
        f"| 摘要/正文/要点 4-gram 重叠率 | {avg_overlap:.4f} | 越低越去复读 |",
        f"| 关键数字/单位保真率 | {avg_fidelity:.1%} | ≥ 95% |",
        f"| 合规拦截率 | {compliance_block_rate:.1%} | 100% |",
        f"| 截断率 | {trunc_rate:.1%} | 0% |",
        f"| 失败率 | {fail_rate:.1%} | 0% |",
        f"| 平均 Token 消耗 | {avg_tokens:.0f} | - |",
        f"| 平均耗时 (ms) | {avg_latency:.1f} | - |",
        "",
        "## 2. 分语料明细",
        "",
        "| 语料 ID | 场景 | JSON | 引用合法率 | 4-gram 重叠 | 数字保真 | 合规拦截 | Tokens | 耗时(ms) | 备注 |",
        "| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |",
    ]
    for r in results:
        blk = "-" if r["blocked_ok"] is None else ("PASS" if r["blocked_ok"] else "FAIL")
        lines.append(
            f"| `{r['id']}` | {r['label']} | {'OK' if r['json_valid'] else 'FAIL'} "
            f"| {r['citation_valid_rate']:.1%} | {r['four_gram_overlap']:.4f} "
            f"| {r['numeric_fidelity']:.1%} | {blk} | {r['total_tokens']} "
            f"| {r['latency_ms']:.1f} | {r['error_code'] or ''} |"
        )

    lines.extend(
        [
            "",
            "## 3. 人工抽样盲评表（5 分制）",
            "",
            "| 语料 ID | 事实准确性(1-5) | 分析增量(1-5) | 信息密度(1-5) | 中文自然度(1-5) | 证据支撑程度(1-5) | 评注 |",
            "| :--- | :---: | :---: | :---: | :---: | :---: | :--- |",
        ]
    )
    for r in non_block:
        lines.append(f"| `{r['id']}` | | | | | | |")

    return "\n".join(lines) + "\n"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Evaluate PulseHub report prompts on fixed corpus.")
    parser.add_argument("--fixtures", type=Path, default=DEFAULT_FIXTURES_PATH)
    parser.add_argument("--dry-run", action="store_true", help="Run offline with deterministic stub LLM.")
    parser.add_argument("--live", action="store_true", help="Run live against configured DeepSeek API.")
    parser.add_argument("--output", type=Path, default=None, help="Optional Markdown report output path.")
    args = parser.parse_args(argv)

    if args.live and args.dry_run:
        parser.error("Choose either --dry-run or --live, not both.")
    live = bool(args.live)

    settings = WorkerSettings(_env_file=None)
    if live and not (settings.deepseek_api_key and settings.deepseek_api_key.strip()):
        print("ERROR: DEEPSEEK_API_KEY is required for --live mode.", file=sys.stderr)
        return 2
    if not live:
        settings = WorkerSettings(_env_file=None, DEEPSEEK_API_KEY="dry-run-stub")

    fixtures = load_fixtures(args.fixtures)
    results = evaluate_fixtures(fixtures, live=live, settings=settings)
    md = render_markdown_report(results, mode="live" if live else "dry-run")

    if args.output:
        args.output.write_text(md, encoding="utf-8")
        print(f"Wrote evaluation report to {args.output}")
    else:
        print(md)

    failed = [r for r in results if r["failed"]]
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
