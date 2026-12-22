#!/bin/sh
set -e

if [ -d /run/systemd/system ]; then
    systemctl daemon-reload >/dev/null 2>&1 || true
fi

# Operational state (/var/lib/pcwatch), logs (/var/log/pcwatch), and config (/etc/pcwatch)
# are intentionally preserved across removal and upgrades.
