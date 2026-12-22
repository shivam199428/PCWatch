#!/bin/sh
set -e

# Only stop/disable on full package removal (deb: remove/purge, rpm: $1 == 0)
if [ "$1" = "remove" ] || [ "$1" = "purge" ] || [ "$1" = "0" ]; then
    if [ -d /run/systemd/system ]; then
        systemctl stop pcwatch-agent.service >/dev/null 2>&1 || true
        systemctl disable pcwatch-agent.service >/dev/null 2>&1 || true
    fi
fi
