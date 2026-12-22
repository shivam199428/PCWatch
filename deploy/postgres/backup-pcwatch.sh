#!/usr/bin/env bash
set -euo pipefail

BACKUP_DIR="${BACKUP_DIR:-/var/backups/pcwatch}"
DB_NAME="${DB_NAME:-pcwatch}"
DB_HOST="${DB_HOST:-127.0.0.1}"
DB_PORT="${DB_PORT:-5432}"
DB_USER="${DB_USER:-pcwatch_migrator}"
RETENTION_DAYS="${RETENTION_DAYS:-14}"

mkdir -p "$BACKUP_DIR"
chmod 0700 "$BACKUP_DIR"

TS="$(date -u +%Y%m%dT%H%M%SZ)"
OUT_FILE="$BACKUP_DIR/pcwatch-${TS}.dump"

pg_dump -h "$DB_HOST" -p "$DB_PORT" -U "$DB_USER" -Fc -f "$OUT_FILE" "$DB_NAME"
sha256sum "$OUT_FILE" > "${OUT_FILE}.sha256"
chmod 0600 "$OUT_FILE" "${OUT_FILE}.sha256"

# Verify archive readability
pg_restore --list "$OUT_FILE" >/dev/null

# Prune old backups
find "$BACKUP_DIR" -name "pcwatch-*.dump*" -mtime +"$RETENTION_DAYS" -delete
echo "Backup verified: $OUT_FILE"
