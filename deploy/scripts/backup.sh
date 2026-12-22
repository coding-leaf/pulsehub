#!/usr/bin/env bash
set -euo pipefail

# PulseHub production backup script (MongoDB + Qdrant collection snapshots)
# Usage: bash deploy/scripts/backup.sh [backup_base_dir]

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
ENV_FILE="${ENV_FILE:-${REPO_ROOT}/.env}"

usage() {
  cat <<'EOF'
Usage: backup.sh [backup_base_dir]

Creates a timestamped backup directory containing:
  1. MongoDB compressed archive via mongodump (--archive --gzip)
  2. Qdrant collection snapshots (articles_vec, radars_vec) when Qdrant is reachable

Environment variables (loaded from .env if present):
  MONGO_CONTAINER      MongoDB container name (default: pulsehub-prod-mongo)
  MONGO_ROOT_USER      MongoDB root username (default: pulsehub_admin)
  MONGO_ROOT_PASSWORD  MongoDB root password
  MONGO_DATABASE       MongoDB database name (default: pulsehub)
  QDRANT_CONTAINER     Qdrant container name (default: pulsehub-prod-qdrant)
  QDRANT_BACKUP_URL    Qdrant HTTP base URL for curl snapshot trigger (default: $QDRANT_URL or http://127.0.0.1:6333)
  QDRANT_API_KEY       Qdrant API key header value
EOF
}

if [[ "${1:-}" == "-h" || "${1:-}" == "--help" ]]; then
  usage
  exit 0
fi

if [[ -f "${ENV_FILE}" ]]; then
  set -a
  # shellcheck disable=SC1090
  source "${ENV_FILE}"
  set +a
fi

BACKUP_BASE_DIR="${1:-${REPO_ROOT}/backups}"
TIMESTAMP="$(date -u +%Y%m%dT%H%M%SZ)"
TARGET_DIR="${BACKUP_BASE_DIR}/pulsehub-${TIMESTAMP}"

MONGO_CONTAINER="${MONGO_CONTAINER:-pulsehub-prod-mongo}"
QDRANT_CONTAINER="${QDRANT_CONTAINER:-pulsehub-prod-qdrant}"
MONGO_ROOT_USER="${MONGO_ROOT_USER:-pulsehub_admin}"
MONGO_ROOT_PASSWORD="${MONGO_ROOT_PASSWORD:-change-mongo-root-password-in-prod}"
MONGO_DATABASE="${MONGO_DATABASE:-pulsehub}"
QDRANT_API_KEY="${QDRANT_API_KEY:-}"
QDRANT_BACKUP_URL="${QDRANT_BACKUP_URL:-${QDRANT_URL:-http://127.0.0.1:6333}}"
QDRANT_BACKUP_URL="${QDRANT_BACKUP_URL%/}"
QDRANT_COLLECTIONS=("articles_vec" "radars_vec")

if ! command -v docker >/dev/null 2>&1; then
  echo "[ERROR] docker CLI not found in PATH." >&2
  exit 1
fi

if [[ "$(docker inspect -f '{{.State.Running}}' "${MONGO_CONTAINER}" 2>/dev/null || true)" != "true" ]]; then
  echo "[ERROR] MongoDB container '${MONGO_CONTAINER}' is not running." >&2
  exit 1
fi

mkdir -p "${TARGET_DIR}"

MONGO_ARCHIVE="${TARGET_DIR}/mongodb.archive.gz"
echo "[INFO] Dumping MongoDB database '${MONGO_DATABASE}' from '${MONGO_CONTAINER}'..."
docker exec -i \
  -e MONGODUMP_USER="${MONGO_ROOT_USER}" \
  -e MONGODUMP_PASS="${MONGO_ROOT_PASSWORD}" \
  -e MONGODUMP_DB="${MONGO_DATABASE}" \
  "${MONGO_CONTAINER}" \
  sh -c 'exec mongodump --username="$MONGODUMP_USER" --password="$MONGODUMP_PASS" --authenticationDatabase=admin --db="$MONGODUMP_DB" --archive --gzip' \
  > "${MONGO_ARCHIVE}"

if [[ ! -s "${MONGO_ARCHIVE}" ]]; then
  echo "[ERROR] MongoDB backup archive is empty: ${MONGO_ARCHIVE}" >&2
  rm -f "${MONGO_ARCHIVE}"
  exit 1
fi
echo "[OK] MongoDB archive created: ${MONGO_ARCHIVE}"

QDRANT_STATUS="skipped"
if ! command -v curl >/dev/null 2>&1; then
  echo "[WARN] curl not found; skipping Qdrant collection snapshots." >&2
else
  CURL_AUTH_ARGS=()
  if [[ -n "${QDRANT_API_KEY}" ]]; then
    CURL_AUTH_ARGS=(-H "api-key: ${QDRANT_API_KEY}")
  fi

  if curl -fsS --max-time 5 "${QDRANT_BACKUP_URL}/healthz" >/dev/null 2>&1; then
    QDRANT_DIR="${TARGET_DIR}/qdrant"
    mkdir -p "${QDRANT_DIR}"
    QDRANT_STATUS="completed"

    for col in "${QDRANT_COLLECTIONS[@]}"; do
      echo "[INFO] Triggering Qdrant snapshot for collection '${col}'..."
      if response="$(curl -fsS --max-time 30 -X POST "${CURL_AUTH_ARGS[@]}" "${QDRANT_BACKUP_URL}/collections/${col}/snapshots" 2>&1)"; then
        printf '%s\n' "${response}" > "${QDRANT_DIR}/${col}.snapshot.json"
        snap_name="$(printf '%s' "${response}" | sed -n 's/.*"name"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -n 1)"
        if [[ -n "${snap_name}" ]]; then
          if curl -fsSL --max-time 120 "${CURL_AUTH_ARGS[@]}" \
            "${QDRANT_BACKUP_URL}/collections/${col}/snapshots/${snap_name}" \
            -o "${QDRANT_DIR}/${col}-${snap_name}"; then
            echo "[OK] Downloaded Qdrant snapshot: ${QDRANT_DIR}/${col}-${snap_name}"
          else
            echo "[WARN] Triggered Qdrant snapshot '${snap_name}' for '${col}', but failed to download archive locally (snapshot remains stored inside '${QDRANT_CONTAINER}')." >&2
            QDRANT_STATUS="partial"
          fi
        else
          echo "[WARN] Snapshot triggered for '${col}', but could not parse snapshot name from response." >&2
          QDRANT_STATUS="partial"
        fi
      else
        echo "[WARN] Failed to snapshot Qdrant collection '${col}' at ${QDRANT_BACKUP_URL}: ${response}" >&2
        QDRANT_STATUS="partial"
      fi
    done
  else
    echo "[WARN] Qdrant unreachable at ${QDRANT_BACKUP_URL} (container '${QDRANT_CONTAINER}' is internal-only on pulsehub-net by default). Skipping Qdrant snapshots." >&2
    QDRANT_STATUS="unreachable"
  fi
fi

cat > "${TARGET_DIR}/backup-manifest.txt" <<EOF
created_at_utc=${TIMESTAMP}
mongo_container=${MONGO_CONTAINER}
mongo_database=${MONGO_DATABASE}
mongo_archive=mongodb.archive.gz
qdrant_container=${QDRANT_CONTAINER}
qdrant_status=${QDRANT_STATUS}
EOF

echo "[DONE] Backup complete: ${TARGET_DIR}"
