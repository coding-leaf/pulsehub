#!/usr/bin/env bash
set -euo pipefail

# PulseHub production restore script (MongoDB + Qdrant recovery instructions)
# Usage: bash deploy/scripts/restore.sh <backup_dir> --yes

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
ENV_FILE="${ENV_FILE:-${REPO_ROOT}/.env}"

usage() {
  cat <<'EOF'
Usage: restore.sh <backup_dir> --yes

Restores MongoDB from <backup_dir>/mongodb.archive.gz using mongorestore (--archive --gzip --drop)
and prints Qdrant snapshot restoration instructions.

Options:
  --yes    Required confirmation flag before dropping and overwriting existing MongoDB collections
  -h, --help  Show this help message
EOF
}

BACKUP_DIR=""
CONFIRMED="false"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --yes)
      CONFIRMED="true"
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    -*)
      echo "[ERROR] Unknown option: $1" >&2
      usage >&2
      exit 1
      ;;
    *)
      if [[ -z "${BACKUP_DIR}" ]]; then
        BACKUP_DIR="$1"
        shift
      else
        echo "[ERROR] Unexpected extra argument: $1" >&2
        usage >&2
        exit 1
      fi
      ;;
  esac
done

if [[ -z "${BACKUP_DIR}" ]]; then
  echo "[ERROR] Missing required <backup_dir> argument." >&2
  usage >&2
  exit 1
fi

if [[ ! -d "${BACKUP_DIR}" ]]; then
  echo "[ERROR] Backup directory does not exist: ${BACKUP_DIR}" >&2
  exit 1
fi

MONGO_ARCHIVE="${BACKUP_DIR}/mongodb.archive.gz"
if [[ ! -s "${MONGO_ARCHIVE}" ]]; then
  echo "[ERROR] MongoDB backup archive not found or empty: ${MONGO_ARCHIVE}" >&2
  exit 1
fi

if [[ -f "${ENV_FILE}" ]]; then
  set -a
  # shellcheck disable=SC1090
  source "${ENV_FILE}"
  set +a
fi

MONGO_CONTAINER="${MONGO_CONTAINER:-pulsehub-prod-mongo}"
QDRANT_CONTAINER="${QDRANT_CONTAINER:-pulsehub-prod-qdrant}"
MONGO_ROOT_USER="${MONGO_ROOT_USER:-pulsehub_admin}"
MONGO_ROOT_PASSWORD="${MONGO_ROOT_PASSWORD:-change-mongo-root-password-in-prod}"
MONGO_DATABASE="${MONGO_DATABASE:-pulsehub}"

if [[ "${CONFIRMED}" != "true" ]]; then
  cat >&2 <<EOF
[ABORTED] Refusing to overwrite MongoDB without explicit confirmation.
  Target container : ${MONGO_CONTAINER}
  Target database  : ${MONGO_DATABASE}
  Backup archive   : ${MONGO_ARCHIVE}

Re-run with --yes to confirm dropping and restoring collections:
  bash deploy/scripts/restore.sh "${BACKUP_DIR}" --yes
EOF
  exit 1
fi

if ! command -v docker >/dev/null 2>&1; then
  echo "[ERROR] docker CLI not found in PATH." >&2
  exit 1
fi

if [[ "$(docker inspect -f '{{.State.Running}}' "${MONGO_CONTAINER}" 2>/dev/null || true)" != "true" ]]; then
  echo "[ERROR] MongoDB container '${MONGO_CONTAINER}' is not running." >&2
  exit 1
fi

echo "[INFO] Restoring MongoDB database '${MONGO_DATABASE}' into '${MONGO_CONTAINER}' from '${MONGO_ARCHIVE}'..."
docker exec -i \
  -e MONGORESTORE_USER="${MONGO_ROOT_USER}" \
  -e MONGORESTORE_PASS="${MONGO_ROOT_PASSWORD}" \
  -e MONGORESTORE_DB="${MONGO_DATABASE}" \
  "${MONGO_CONTAINER}" \
  sh -c 'exec mongorestore --username="$MONGORESTORE_USER" --password="$MONGORESTORE_PASS" --authenticationDatabase=admin --nsInclude="${MONGORESTORE_DB}.*" --archive --gzip --drop' \
  < "${MONGO_ARCHIVE}"

echo "[OK] MongoDB restore completed for database '${MONGO_DATABASE}'."

echo ""
echo "=== Qdrant Snapshot Restore Instructions ==="
if [[ -d "${BACKUP_DIR}/qdrant" ]]; then
  echo "Detected Qdrant backup files under ${BACKUP_DIR}/qdrant:"
  ls -1 "${BACKUP_DIR}/qdrant" || true
else
  echo "No local Qdrant snapshot files were found under ${BACKUP_DIR}/qdrant."
fi

cat <<EOF

To restore Qdrant collections ('articles_vec' and 'radars_vec') into '${QDRANT_CONTAINER}':
  1. Ensure Qdrant HTTP API (port 6333) is reachable via local tunnel or internal network.
  2. Upload each saved .snapshot file with your QDRANT_API_KEY:
       curl -fsS -X POST \\
         -H "api-key: \${QDRANT_API_KEY}" \\
         -F "snapshot=@${BACKUP_DIR}/qdrant/articles_vec-<snapshot-file>.snapshot" \\
         "http://127.0.0.1:6333/collections/articles_vec/snapshots/upload?priority=snapshot"

       curl -fsS -X POST \\
         -H "api-key: \${QDRANT_API_KEY}" \\
         -F "snapshot=@${BACKUP_DIR}/qdrant/radars_vec-<snapshot-file>.snapshot" \\
         "http://127.0.0.1:6333/collections/radars_vec/snapshots/upload?priority=snapshot"
  3. Re-initialize collections/indexes if needed:
       docker compose -f deploy/docker-compose.prod.yml exec worker-consumer python -X utf8 -m pulsehub_worker.cli init-db
EOF
