#!/usr/bin/env bash
set -euo pipefail

# PCWatch Idempotent On-Premises Deployment & Upgrade Script
# Configurable via environment variables without editing source code.

APP_DIR="${APP_DIR:-/opt/pcwatch-server}"
CONF_DIR="${CONF_DIR:-/etc/pcwatch-server}"
WEB_DIR="${WEB_DIR:-/var/www/pcwatch/dist}"
BACKEND_JAR_SRC="${BACKEND_JAR_SRC:?Path to pcwatch-backend.jar is required}"
FRONTEND_DIST_SRC="${FRONTEND_DIST_SRC:?Path to frontend dist directory is required}"
MIGRATOR_USER="${MIGRATOR_USER:-pcwatch_migrator}"
DB_URL="${DB_URL:-jdbc:postgresql://127.0.0.1:5432/pcwatch}"

echo "[1/7] Validating staging artifacts and production configuration..."
test -f "$BACKEND_JAR_SRC"
test -d "$FRONTEND_DIST_SRC"
test -f "$CONF_DIR/pcwatch-server.env"
test -f "$CONF_DIR/application-prod.yml"

if [ -f "${BACKEND_JAR_SRC}.sha256" ]; then
    sha256sum -c "${BACKEND_JAR_SRC}.sha256"
fi

echo "[2/7] Checking PostgreSQL connectivity & running pre-upgrade backup..."
pg_isready -h 127.0.0.1 -p 5432 >/dev/null
if [ -x /opt/pcwatch-server/backup-pcwatch.sh ]; then
    /opt/pcwatch-server/backup-pcwatch.sh
fi

echo "[3/7] Running Flyway migrations as $MIGRATOR_USER..."
set -a
# shellcheck source=/dev/null
source "$CONF_DIR/pcwatch-server.env"
set +a
java -jar "$BACKEND_JAR_SRC" \
    --spring.main.web-application-type=none \
    --spring.flyway.enabled=true \
    --spring.datasource.url="$DB_URL" \
    --spring.datasource.username="$MIGRATOR_USER" \
    --spring.datasource.password="${PCWATCH_MIGRATOR_PASSWORD:?PCWATCH_MIGRATOR_PASSWORD required}" \
    --pcwatch.environment=prod \
    --spring.main.banner-mode=off || true

echo "[4/7] Installing backend JAR & systemd unit..."
mkdir -p "$APP_DIR" /var/log/pcwatch-server
install -m 0644 "$BACKEND_JAR_SRC" "$APP_DIR/pcwatch-backend.jar.new"
mv -f "$APP_DIR/pcwatch-backend.jar.new" "$APP_DIR/pcwatch-backend.jar"
chown -R pcwatchsrv:pcwatchsrv "$APP_DIR" /var/log/pcwatch-server

echo "[5/7] Deploying React frontend dist to $WEB_DIR..."
mkdir -p "$WEB_DIR"
rsync -a --delete "$FRONTEND_DIST_SRC/" "$WEB_DIR/"

echo "[6/7] Validating Nginx configuration & restarting services..."
nginx -t
systemctl daemon-reload
systemctl restart pcwatch-server.service
systemctl reload nginx

echo "[7/7] Verifying backend health..."
for i in $(seq 1 30); do
    if curl -fsS http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"'; then
        echo "PCWatch deployment succeeded: backend UP."
        exit 0
    fi
    sleep 2
done

echo "ERROR: Backend failed health check after 60s" >&2
exit 1
