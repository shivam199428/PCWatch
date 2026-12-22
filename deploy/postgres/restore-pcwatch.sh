#!/usr/bin/env bash
set -euo pipefail

if [ $# -lt 1 ]; then
    echo "Usage: $0 <backup.dump> [target_db]"
    exit 1
fi

DUMP_FILE="$1"
TARGET_DB="${2:-pcwatch}"
DB_HOST="${DB_HOST:-127.0.0.1}"
DB_PORT="${DB_PORT:-5432}"
DB_USER="${DB_USER:-pcwatch_migrator}"

if [ -f "${DUMP_FILE}.sha256" ]; then
    sha256sum -c "${DUMP_FILE}.sha256"
fi

pg_restore -h "$DB_HOST" -p "$DB_PORT" -U "$DB_USER" -d "$TARGET_DB" --clean --if-exists --no-owner "$DUMP_FILE"
echo "Restore completed into $TARGET_DB"
