"""In-memory test doubles for MongoDB, Redis, Qdrant, Embedder, and LLM."""

from __future__ import annotations

import copy
import math
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any


def _get_nested(doc: dict[str, Any], key: str) -> Any:
    if "." not in key:
        return doc.get(key)
    cur: Any = doc
    for part in key.split("."):
        if not isinstance(cur, dict):
            return None
        cur = cur.get(part)
    return cur


def _set_nested(doc: dict[str, Any], key: str, value: Any) -> None:
    if "." not in key:
        doc[key] = value
        return
    parts = key.split(".")
    cur = doc
    for part in parts[:-1]:
        nxt = cur.get(part)
        if not isinstance(nxt, dict):
            nxt = {}
            cur[part] = nxt
        cur = nxt
    cur[parts[-1]] = value


def _inc_nested(doc: dict[str, Any], key: str, delta: Any) -> None:
    if "." not in key:
        doc[key] = (doc.get(key) or 0) + delta
        return
    parts = key.split(".")
    cur = doc
    for part in parts[:-1]:
        nxt = cur.get(part)
        if not isinstance(nxt, dict):
            nxt = {}
            cur[part] = nxt
        cur = nxt
    leaf = parts[-1]
    cur[leaf] = (cur.get(leaf) or 0) + delta


def _cmp_dt(val: Any) -> Any:
    if isinstance(val, datetime) and val.tzinfo is None:
        return val.replace(tzinfo=timezone.utc)
    return val


def _match_filter(doc: dict[str, Any], query: dict[str, Any]) -> bool:
    for key, expected in query.items():
        if key == "$or":
            if not any(_match_filter(doc, sub) for sub in expected):
                return False
            continue
        if key == "$and":
            if not all(_match_filter(doc, sub) for sub in expected):
                return False
            continue
        actual = _get_nested(doc, key)
        if isinstance(expected, dict):
            for op, val in expected.items():
                if op == "$type":
                    if val == "string" and not isinstance(actual, str):
                        return False
                    if val == "int" and (not isinstance(actual, int) or isinstance(actual, bool)):
                        return False
                    if val == "bool" and not isinstance(actual, bool):
                        return False
                    if val == "number" and (
                        not isinstance(actual, (int, float)) or isinstance(actual, bool)
                    ):
                        return False
                    if val == "array" and not isinstance(actual, list):
                        return False
                    if val == "object" and not isinstance(actual, dict):
                        return False
                    if val == "null" and actual is not None:
                        return False
                if op == "$ne" and actual == val:
                    return False
                if op == "$in" and actual not in val:
                    return False
                if op == "$nin" and actual in val:
                    return False
                if op in ("$gte", "$gt", "$lte", "$lt"):
                    if actual is None:
                        return False
                    a_cmp = _cmp_dt(actual)
                    v_cmp = _cmp_dt(val)
                    if op == "$gte" and a_cmp < v_cmp:
                        return False
                    if op == "$gt" and a_cmp <= v_cmp:
                        return False
                    if op == "$lte" and a_cmp > v_cmp:
                        return False
                    if op == "$lt" and a_cmp >= v_cmp:
                        return False
        elif actual != expected:
            return False
    return True


class FakeUpdateResult:
    def __init__(self, upserted_id: Any = None, modified_count: int = 0) -> None:
        self.upserted_id = upserted_id
        self.modified_count = modified_count


class FakeDeleteResult:
    def __init__(self, deleted_count: int = 0) -> None:
        self.deleted_count = deleted_count


class FakeCollection:
    """Minimal in-memory MongoDB collection supporting Slice 1 worker operations."""

    def __init__(self, name: str) -> None:
        self.name = name
        self.docs: list[dict[str, Any]] = []
        self.indexes: list[dict[str, Any]] = []
        self.raise_on_update: Exception | None = None

    def create_index(self, keys: list[tuple[str, int]], **kwargs: Any) -> str:
        name = kwargs.get("name") or "_".join(f"{k}_{d}" for k, d in keys)
        for existing in self.indexes:
            if existing["name"] == name:
                return name
        self.indexes.append({"name": name, "keys": list(keys), **kwargs})
        return name

    def find(
        self,
        query: dict[str, Any] | None = None,
        projection: dict[str, Any] | None = None,
    ) -> list[dict[str, Any]]:
        q = query or {}
        return [copy.deepcopy(d) for d in self.docs if _match_filter(d, q)]

    def find_one(self, query: dict[str, Any]) -> dict[str, Any] | None:
        for d in self.docs:
            if _match_filter(d, query):
                return copy.deepcopy(d)
        return None

    def update_one(
        self,
        query: dict[str, Any],
        update: dict[str, Any],
        upsert: bool = False,
    ) -> FakeUpdateResult:
        if self.raise_on_update is not None:
            raise self.raise_on_update

        for idx, d in enumerate(self.docs):
            if _match_filter(d, query):
                if "$set" in update:
                    for k, v in update["$set"].items():
                        _set_nested(d, k, copy.deepcopy(v))
                if "$inc" in update:
                    for k, v in update["$inc"].items():
                        _inc_nested(d, k, v)
                self.docs[idx] = d
                return FakeUpdateResult(upserted_id=None, modified_count=1)

        if not upsert:
            return FakeUpdateResult(upserted_id=None, modified_count=0)

        new_doc: dict[str, Any] = {}
        for k, v in query.items():
            if not k.startswith("$") and not isinstance(v, dict):
                _set_nested(new_doc, k, copy.deepcopy(v))
        if "$setOnInsert" in update:
            for k, v in update["$setOnInsert"].items():
                _set_nested(new_doc, k, copy.deepcopy(v))
        if "$set" in update:
            for k, v in update["$set"].items():
                _set_nested(new_doc, k, copy.deepcopy(v))
        if "$inc" in update:
            for k, v in update["$inc"].items():
                _inc_nested(new_doc, k, v)
        self.docs.append(new_doc)
        return FakeUpdateResult(upserted_id=f"fake_{len(self.docs)}", modified_count=0)

    def find_one_and_update(
        self,
        query: dict[str, Any],
        update: dict[str, Any],
        upsert: bool = False,
        return_document: Any = False,
        **_kwargs: Any,
    ) -> dict[str, Any] | None:
        if self.raise_on_update is not None:
            raise self.raise_on_update

        for idx, d in enumerate(self.docs):
            if _match_filter(d, query):
                before = copy.deepcopy(d)
                if "$set" in update:
                    for k, v in update["$set"].items():
                        _set_nested(d, k, copy.deepcopy(v))
                if "$inc" in update:
                    for k, v in update["$inc"].items():
                        _inc_nested(d, k, v)
                self.docs[idx] = d
                return copy.deepcopy(d) if return_document else before

        if not upsert:
            return None

        new_doc: dict[str, Any] = {}
        for k, v in query.items():
            if not k.startswith("$") and not isinstance(v, dict):
                _set_nested(new_doc, k, copy.deepcopy(v))
        if "$setOnInsert" in update:
            for k, v in update["$setOnInsert"].items():
                _set_nested(new_doc, k, copy.deepcopy(v))
        if "$set" in update:
            for k, v in update["$set"].items():
                _set_nested(new_doc, k, copy.deepcopy(v))
        if "$inc" in update:
            for k, v in update["$inc"].items():
                _inc_nested(new_doc, k, v)
        self.docs.append(new_doc)
        return copy.deepcopy(new_doc) if return_document else None

    def insert_one(self, doc: dict[str, Any]) -> Any:
        self.docs.append(copy.deepcopy(doc))
        return f"fake_{len(self.docs)}"

    def insert_many(self, docs: list[dict[str, Any]]) -> list[Any]:
        return [self.insert_one(d) for d in docs]

    def delete_many(self, query: dict[str, Any]) -> FakeDeleteResult:
        q = query or {}
        kept = [d for d in self.docs if not _match_filter(d, q)]
        deleted = len(self.docs) - len(kept)
        self.docs = kept
        return FakeDeleteResult(deleted_count=deleted)


class _FakeMongoAdmin:
    def __init__(self, db: "FakeMongoDb") -> None:
        self._db = db

    def command(self, cmd: str, *args: Any, **kwargs: Any) -> dict[str, Any]:
        if self._db.fail_ping:
            raise RuntimeError("fake mongo ping failure")
        return {"ok": 1.0, "command": cmd}


class FakeMongoDb:
    def __init__(self) -> None:
        self.collections: dict[str, FakeCollection] = {}
        self.collection_options: dict[str, dict[str, Any]] = {}
        self.fail_ping: bool = False
        self.admin = _FakeMongoAdmin(self)

    @property
    def client(self) -> "FakeMongoDb":
        return self

    def command(self, cmd: str, *args: Any, **kwargs: Any) -> dict[str, Any]:
        return self.admin.command(cmd, *args, **kwargs)

    def list_collection_names(self) -> list[str]:
        return list(set(self.collections.keys()) | set(self.collection_options.keys()))

    def create_collection(self, name: str, **kwargs: Any) -> FakeCollection:
        if name in self.collection_options or name in self.collections:
            raise RuntimeError(f"NamespaceExists: collection {name} already exists")
        self.collection_options[name] = copy.deepcopy(kwargs)
        self.collections[name] = FakeCollection(name)
        return self.collections[name]

    def __getitem__(self, name: str) -> FakeCollection:
        if name not in self.collections:
            self.collections[name] = FakeCollection(name)
        return self.collections[name]


class FakeRedis:
    """In-memory Redis fake supporting sets, TTLs, NX locks, hashes, and Streams."""

    def __init__(self) -> None:
        self.kv: dict[str, Any] = {}
        self.sets: dict[str, set[str]] = {}
        self.hashes: dict[str, dict[str, int]] = {}
        self.lists: dict[str, list[str]] = {}
        self.ttls: dict[str, int] = {}
        self.streams: dict[str, list[tuple[str, dict[str, str]]]] = {}
        self.groups: dict[tuple[str, str], dict[str, Any]] = {}
        self.acked: list[tuple[str, str, str]] = []
        self._seq = 0
        self.fail_ping: bool = False

    def ping(self) -> bool:
        if self.fail_ping:
            raise RuntimeError("fake redis ping failure")
        return True

    def rpush(self, key: str, *values: str) -> int:
        bucket = self.lists.setdefault(key, [])
        for val in values:
            bucket.append(str(val))
        return len(bucket)

    def lpop(self, key: str) -> str | None:
        bucket = self.lists.get(key)
        if not bucket:
            return None
        return bucket.pop(0)

    def blpop(self, keys: str | list[str], timeout: int = 0) -> tuple[str, str] | None:
        key_list = [keys] if isinstance(keys, str) else list(keys)
        for key in key_list:
            val = self.lpop(key)
            if val is not None:
                return (key, val)
        return None

    def lrange(self, key: str, start: int, end: int) -> list[str]:
        bucket = self.lists.get(key, [])
        if end == -1:
            return list(bucket[start:])
        return list(bucket[start : end + 1])

    def sadd(self, key: str, *values: str) -> int:
        bucket = self.sets.setdefault(key, set())
        before = len(bucket)
        for val in values:
            bucket.add(str(val))
        return len(bucket) - before

    def sismember(self, key: str, value: str) -> bool:
        return str(value) in self.sets.get(key, set())

    def expire(self, key: str, seconds: int) -> bool:
        self.ttls[key] = seconds
        return True

    def set(
        self,
        key: str,
        value: Any,
        *,
        nx: bool = False,
        px: int | None = None,
        ex: int | None = None,
    ) -> bool:
        if nx and key in self.kv:
            return False
        self.kv[key] = value
        if px is not None:
            self.ttls[key] = px // 1000
        elif ex is not None:
            self.ttls[key] = ex
        return True

    def setex(self, key: str, time: int, value: Any) -> bool:
        return self.set(key, value, ex=time)

    def get(self, key: str) -> Any:
        return self.kv.get(key)

    def delete(self, key: str) -> int:
        return 1 if self.kv.pop(key, None) is not None else 0

    def hincrby(self, key: str, field: str, amount: int = 1) -> int:
        bucket = self.hashes.setdefault(key, {})
        bucket[field] = bucket.get(field, 0) + amount
        return bucket[field]

    def hdel(self, key: str, *fields: str) -> int:
        bucket = self.hashes.get(key, {})
        removed = 0
        for f in fields:
            if f in bucket:
                del bucket[f]
                removed += 1
        return removed

    def xadd(
        self,
        stream: str,
        fields: dict[str, Any],
        *,
        maxlen: int | None = None,
        approximate: bool = True,
    ) -> str:
        self._seq += 1
        entry_id = f"{self._seq}-0"
        row = {str(k): str(v) for k, v in fields.items()}
        entries = self.streams.setdefault(stream, [])
        entries.append((entry_id, row))
        if maxlen is not None and len(entries) > maxlen:
            del entries[: len(entries) - maxlen]
        return entry_id

    def xgroup_create(self, stream: str, group: str, id: str = "0", mkstream: bool = True) -> bool:
        if mkstream:
            self.streams.setdefault(stream, [])
        key = (stream, group)
        if key in self.groups:
            raise RuntimeError("BUSYGROUP Consumer Group name already exists")
        self.groups[key] = {"cursor": 0, "pending": {}, "deliveries": {}}
        return True

    def xautoclaim(
        self,
        stream: str,
        group: str,
        consumer: str,
        *,
        min_idle_time: int = 0,
        start_id: str = "0-0",
        count: int = 10,
    ) -> tuple[str, list[tuple[str, dict[str, str]]], list[str]]:
        state = self.groups.get((stream, group))
        if not state:
            return ("0-0", [], [])
        pending_ids = list(state["pending"].keys())[:count]
        claimed: list[tuple[str, dict[str, str]]] = []
        for eid in pending_ids:
            fields = state["pending"][eid]
            state["deliveries"][eid] = state["deliveries"].get(eid, 1) + 1
            claimed.append((eid, fields))
        return ("0-0", claimed, [])

    def xreadgroup(
        self,
        group: str,
        consumer: str,
        streams: dict[str, str],
        *,
        count: int = 10,
        block: int = 0,
    ) -> list[tuple[str, list[tuple[str, dict[str, str]]]]]:
        results = []
        for stream_name, _pos in streams.items():
            state = self.groups.setdefault(
                (stream_name, group),
                {"cursor": 0, "pending": {}, "deliveries": {}},
            )
            entries = self.streams.get(stream_name, [])
            start = state["cursor"]
            batch = entries[start : start + count]
            state["cursor"] = start + len(batch)
            for eid, fields in batch:
                state["pending"][eid] = fields
                state["deliveries"][eid] = state["deliveries"].get(eid, 0) + 1
            if batch:
                results.append((stream_name, batch))
        return results

    def xpending_range(
        self,
        stream: str,
        group: str,
        *,
        min: str = "-",
        max: str = "+",
        count: int = 10,
    ) -> list[dict[str, Any]]:
        state = self.groups.get((stream, group))
        if not state:
            return []
        out = []
        for eid in state["pending"]:
            if (min == "-" or eid >= min) and (max == "+" or eid <= max):
                out.append(
                    {
                        "message_id": eid,
                        "times_delivered": state["deliveries"].get(eid, 1),
                    }
                )
        return out[:count]

    def xack(self, stream: str, group: str, *entry_ids: str) -> int:
        state = self.groups.get((stream, group))
        acked = 0
        for eid in entry_ids:
            self.acked.append((stream, group, eid))
            if state and eid in state["pending"]:
                del state["pending"][eid]
                acked += 1
        return acked


@dataclass
class FakeScoredPoint:
    id: int
    score: float
    payload: dict[str, Any]


@dataclass
class FakeQueryResponse:
    points: list[FakeScoredPoint]


def _cosine(a: list[float], b: list[float]) -> float:
    if not a or not b or len(a) != len(b):
        return 0.0
    dot = sum(float(x) * float(y) for x, y in zip(a, b, strict=False))
    na = math.sqrt(sum(float(x) * float(x) for x in a))
    nb = math.sqrt(sum(float(y) * float(y) for y in b))
    if na <= 1e-12 or nb <= 1e-12:
        return 0.0
    return dot / (na * nb)


def _eval_qdrant_condition(payload: dict[str, Any], cond: Any) -> bool:
    if getattr(cond, "is_empty", None) is not None:
        val = payload.get(cond.is_empty.key)
        return val is None or val == [] or val == ""
    if getattr(cond, "key", None) is not None and getattr(cond, "match", None) is not None:
        actual = payload.get(cond.key)
        expected = cond.match.value
        if isinstance(actual, list):
            return expected in actual
        return actual == expected
    return True


def _eval_qdrant_filter(payload: dict[str, Any], q_filter: Any) -> bool:
    if q_filter is None:
        return True
    must = getattr(q_filter, "must", None) or []
    should = getattr(q_filter, "should", None) or []
    if must and not all(_eval_qdrant_condition(payload, c) for c in must):
        return False
    if should and not any(_eval_qdrant_condition(payload, c) for c in should):
        return False
    return True


class FakeQdrant:
    """In-memory Qdrant fake tracking collections, payload indexes, points, delete, and query_points."""

    def __init__(self) -> None:
        self.collections: dict[str, Any] = {}
        self.payload_indexes: list[tuple[str, str, Any]] = []
        self.points: dict[str, dict[int, dict[str, Any]]] = {}
        self.fail_ping: bool = False

    def get_collections(self) -> Any:
        if self.fail_ping:
            raise RuntimeError("fake qdrant collections failure")
        return type(
            "FakeCollectionsResp",
            (),
            {"collections": [type("FakeCol", (), {"name": name})() for name in self.collections]},
        )()

    def collection_exists(self, collection_name: str) -> bool:
        return collection_name in self.collections

    def create_collection(self, collection_name: str, vectors_config: Any) -> bool:
        self.collections[collection_name] = vectors_config
        self.points.setdefault(collection_name, {})
        return True

    def create_payload_index(
        self,
        collection_name: str,
        field_name: str,
        field_schema: Any,
    ) -> None:
        self.payload_indexes.append((collection_name, field_name, field_schema))

    def upsert(self, collection_name: str, points: list[Any]) -> None:
        bucket = self.points.setdefault(collection_name, {})
        for pt in points:
            if isinstance(pt, dict):
                pid, vec, payload = pt["id"], pt["vector"], pt["payload"]
            else:
                pid, vec, payload = pt.id, pt.vector, pt.payload
            bucket[int(pid)] = {"id": int(pid), "vector": list(vec), "payload": dict(payload)}

    def delete(self, collection_name: str, points_selector: Any) -> None:
        bucket = self.points.setdefault(collection_name, {})
        ids = getattr(points_selector, "points", points_selector) or []
        for pid in ids:
            bucket.pop(int(pid), None)

    def set_payload(
        self,
        collection_name: str,
        payload: dict[str, Any],
        points: list[int],
    ) -> None:
        bucket = self.points.setdefault(collection_name, {})
        for pid in points:
            entry = bucket.setdefault(int(pid), {"id": int(pid), "vector": [], "payload": {}})
            entry["payload"].update(payload)

    def query_points(
        self,
        collection_name: str,
        query: list[float],
        query_filter: Any = None,
        limit: int = 10,
        with_payload: bool = True,
    ) -> FakeQueryResponse:
        bucket = self.points.get(collection_name, {})
        scored: list[FakeScoredPoint] = []
        for pid, entry in bucket.items():
            payload = dict(entry.get("payload") or {})
            if not _eval_qdrant_filter(payload, query_filter):
                continue
            score = _cosine(list(query), list(entry.get("vector") or []))
            scored.append(
                FakeScoredPoint(
                    id=int(pid),
                    score=score,
                    payload=payload if with_payload else {},
                )
            )
        scored.sort(key=lambda p: p.score, reverse=True)
        return FakeQueryResponse(points=scored[:limit])


def make_fake_stores() -> Any:
    """Construct a StorageContext backed entirely by in-memory fakes."""
    from pulsehub_worker.config import WorkerSettings
    from pulsehub_worker.storage.stores import StorageContext

    return StorageContext(
        mongo_db=FakeMongoDb(),
        redis=FakeRedis(),
        qdrant=FakeQdrant(),
        settings=WorkerSettings(_env_file=None, OG_FALLBACK_ENABLED=False),
    )
