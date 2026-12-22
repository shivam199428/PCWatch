#!/bin/sh
set -e

if ! getent group pcwatch >/dev/null 2>&1; then
    groupadd --system pcwatch || true
fi

if ! id -u pcwatch >/dev/null 2>&1; then
    useradd --system --gid pcwatch --no-create-home --shell /usr/sbin/nologin pcwatch || true
fi

for grp in systemd-journal adm; do
    if getent group "$grp" >/dev/null 2>&1; then
        usermod -aG "$grp" pcwatch >/dev/null 2>&1 || true
    fi
done

mkdir -p /var/lib/pcwatch /var/log/pcwatch /etc/pcwatch
chown pcwatch:pcwatch /var/lib/pcwatch /var/log/pcwatch
chmod 0700 /var/lib/pcwatch
chmod 0750 /var/log/pcwatch
chown root:pcwatch /etc/pcwatch
chmod 0750 /etc/pcwatch
