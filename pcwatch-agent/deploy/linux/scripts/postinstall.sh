#!/bin/sh
set -e

if [ -f /etc/pcwatch/agent-config.json ]; then
    chown root:pcwatch /etc/pcwatch/agent-config.json
    chmod 0640 /etc/pcwatch/agent-config.json
    /usr/local/bin/pcwatch-agent -config /etc/pcwatch/agent-config.json validate-config
fi

if [ -d /run/systemd/system ]; then
    systemctl daemon-reload
    systemctl enable pcwatch-agent.service >/dev/null 2>&1 || true
    systemctl restart pcwatch-agent.service || systemctl start pcwatch-agent.service
fi
