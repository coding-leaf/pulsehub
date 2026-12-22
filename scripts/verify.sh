#!/usr/bin/env bash
# PulseHub unified verification gate (POSIX bash for Linux/macOS/CI).
# Usage:
#   bash scripts/verify.sh          # full verification
#   bash scripts/verify.sh --fast   # guardrails + static + unit checks only

set -euo pipefail

FAST=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --fast|-f)
      FAST=1
      shift
      ;;
    --help|-h)
      sed -n '2,6p' "$0"
      exit 0
      ;;
    *)
      echo "ERROR: Unknown argument: $1" >&2
      echo "Usage: $0 [--fast]" >&2
      exit 2
      ;;
  esac
done

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
cd "$REPO_ROOT"

if [[ -n "${PYTHON:-}" ]]; then
  PY_BIN="$PYTHON"
elif command -v python3 >/dev/null 2>&1 && python3 -c "import sys" >/dev/null 2>&1; then
  PY_BIN="python3"
elif command -v python >/dev/null 2>&1; then
  PY_BIN="python"
else
  echo "ERROR: Neither python3 nor python found in PATH." >&2
  exit 1
fi

TOTAL_START=$SECONDS
PASS_COUNT=0
FAIL_COUNT=0
RESULTS=()

print_summary() {
  local total_elapsed=$((SECONDS - TOTAL_START))
  local mode="FULL"
  if [[ "$FAST" -eq 1 ]]; then
    mode="FAST"
  fi

  echo ""
  echo "========================================================================"
  echo "PulseHub Verification Summary (${mode})"
  echo "------------------------------------------------------------------------"
  if [[ ${#RESULTS[@]} -gt 0 ]]; then
    local line
    for line in "${RESULTS[@]}"; do
      echo "  ${line}"
    done
  fi
  echo "------------------------------------------------------------------------"
  echo "Result: ${PASS_COUNT} passed, ${FAIL_COUNT} failed | Total elapsed: ${total_elapsed}s"
  echo "========================================================================"
}

trap print_summary EXIT

run_step() {
  local name="$1"
  shift
  local start=$SECONDS

  echo ""
  echo "========================================================================"
  echo "==> ${name}"
  echo "========================================================================"

  # Run inside a subshell with set -euo pipefail so `if` cannot suppress errexit
  # inside multi-command step functions.
  local rc=0
  set +e
  (
    set -euo pipefail
    "$@"
  )
  rc=$?
  set -e

  if [[ $rc -eq 0 ]]; then
    local elapsed=$((SECONDS - start))
    PASS_COUNT=$((PASS_COUNT + 1))
    RESULTS+=("[PASS] ${name} (${elapsed}s)")
    echo "[PASS] ${name} (${elapsed}s)"
  else
    local elapsed=$((SECONDS - start))
    FAIL_COUNT=$((FAIL_COUNT + 1))
    RESULTS+=("[FAIL] ${name} (${elapsed}s)")
    echo "[FAIL] ${name} (${elapsed}s)" >&2
    exit "$rc"
  fi
}

check_forbidden_ui_copy() {
  "$PY_BIN" -X utf8 -c '
import pathlib, re, sys

root = pathlib.Path("apps/web/src")
if not root.is_dir():
    print(f"Directory not found: {root}", file=sys.stderr)
    sys.exit(1)

pattern = re.compile("\u771f\u76f8\u8109\u51b2|\u8f9f\u8c23|\u6253\u5047|\u53cd\u8f6c|\u53e3\u5f84\u5206\u6b67|\u76f2\u533a\u9884\u8b66")
exts = {".ts", ".tsx", ".js", ".jsx", ".mjs", ".cjs", ".vue", ".css", ".scss", ".html", ".json", ".svg", ".md"}
hits = []
for p in sorted(root.rglob("*")):
    if p.is_file() and p.suffix.lower() in exts:
        for i, line in enumerate(p.read_text(encoding="utf-8").splitlines(), 1):
            m = pattern.search(line)
            if m:
                hits.append(f"{p.as_posix()}:{i}: matched {m.group(0)!r}")

if hits:
    for h in hits:
        print(f"  {h}", file=sys.stderr)
    print(f"Found {len(hits)} forbidden legacy UI copy match(es) in apps/web/src.", file=sys.stderr)
    sys.exit(1)
print("No forbidden legacy UI copy found in apps/web/src.")
'
}

sha256_file() {
  local path="$1"
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$path" | awk '{print tolower($1)}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$path" | awk '{print tolower($1)}'
  else
    "$PY_BIN" -c 'import hashlib, sys; print(hashlib.sha256(open(sys.argv[1], "rb").read()).hexdigest())' "$path"
  fi
}

check_sensitive_lexicon_parity() {
  local java_lexicon="apps/api-java/src/main/resources/compliance/sensitive_lexicon.json"
  local py_lexicon="apps/worker-py/src/pulsehub_worker/ai/sensitive_lexicon.json"

  if [[ ! -f "$java_lexicon" ]]; then
    echo "File not found: ${java_lexicon}" >&2
    return 1
  fi
  if [[ ! -f "$py_lexicon" ]]; then
    echo "File not found: ${py_lexicon}" >&2
    return 1
  fi

  local java_hash py_hash
  java_hash="$(sha256_file "$java_lexicon")"
  py_hash="$(sha256_file "$py_lexicon")"

  echo "  java   : ${java_hash}"
  echo "  worker : ${py_hash}"

  if [[ "$java_hash" != "$py_hash" ]]; then
    echo "sensitive_lexicon.json SHA-256 mismatch between api-java and worker-py." >&2
    return 1
  fi
  echo "sensitive_lexicon.json files are byte-for-byte identical."
}

check_mongo_field_snake_case() {
  local domain_dir="apps/api-java/src/main/java/com/pulsehub/api/domain"
  if [[ ! -d "$domain_dir" ]]; then
    echo "Directory not found: ${domain_dir}" >&2
    return 1
  fi

  local matches=""
  if command -v rg >/dev/null 2>&1; then
    matches="$(rg -n --glob '*.java' '@Field\("[^"]*[A-Z][^"]*"\)' "$domain_dir" || true)"
  else
    matches="$(grep -rnE --include='*.java' '@Field\("[^"]*[A-Z][^"]*"\)' "$domain_dir" || true)"
  fi

  if [[ -n "$matches" ]]; then
    echo "$matches" >&2
    echo "Found non-snake_case @Field annotation(s) containing uppercase letters." >&2
    return 1
  fi
  echo "All MongoDB @Field annotations under domain/ are lowercase/snake_case."
}

require_cmd() {
  local cmd="$1"
  if ! command -v "$cmd" >/dev/null 2>&1; then
    echo "Required command not found in PATH: ${cmd}" >&2
    return 1
  fi
}

check_compose_dev() {
  require_cmd docker
  docker compose -f deploy/docker-compose.yml config -q
  echo "deploy/docker-compose.yml is valid."
}

check_compose_prod() {
  require_cmd docker
  docker compose -f deploy/docker-compose.prod.yml config -q
  echo "deploy/docker-compose.prod.yml is valid."
}

check_worker_health() {
  "$PY_BIN" -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['health']))"
}

check_pnpm_web() {
  require_cmd pnpm
  pnpm --dir apps/web "$@"
}

check_java_test() {
  require_cmd mvn
  mvn -f apps/api-java/pom.xml test
}

MODE_BANNER="FULL mode (guardrails + static + unit + full tests + build)"
if [[ "$FAST" -eq 1 ]]; then
  MODE_BANNER="FAST mode (guardrails + static + unit checks)"
fi
echo "PulseHub Verify | Repo: ${REPO_ROOT} | ${MODE_BANNER}"

# --- Fast Guardrails (always run) ---
run_step "[Guardrail] Forbidden legacy UI copy scan (apps/web/src)" check_forbidden_ui_copy
run_step "[Guardrail] Sensitive lexicon SHA-256 parity" check_sensitive_lexicon_parity
run_step "[Guardrail] MongoDB @Field snake_case check" check_mongo_field_snake_case
run_step "[Guardrail] Docker Compose config validation (dev)" check_compose_dev
run_step "[Guardrail] Docker Compose config validation (prod)" check_compose_prod

# --- Fast Static & Unit Checks (always run) ---
run_step "[Python] Ruff lint check" "$PY_BIN" -m ruff check apps/worker-py
run_step "[Python] Ruff format check" "$PY_BIN" -m ruff format --check apps/worker-py
run_step "[Python] Worker CLI health" check_worker_health
run_step "[Web] ESLint check" check_pnpm_web lint
run_step "[Web] Prettier format check" check_pnpm_web format:check
run_step "[Web] Vitest unit tests" check_pnpm_web test
run_step "[Web] TypeScript type-check" check_pnpm_web type-check

# --- Full Checks (skipped with --fast) ---
if [[ "$FAST" -eq 0 ]]; then
  run_step "[Java] Maven test suite" check_java_test
  run_step "[Python] Pytest test suite" "$PY_BIN" -m pytest apps/worker-py/tests
  run_step "[Web] Production build" check_pnpm_web build
else
  echo ""
  echo "Skipping full checks (--fast): Java Maven tests, Python pytest, Web production build."
fi
