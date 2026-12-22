# PCWatch Linux Agent — systemd Service Setup (Phase 6: Monitoring Only)

## 1. Create Dedicated Restricted Service Account
```bash
sudo useradd --system --no-create-home --shell /usr/sbin/nologin pcwatch
```

## 2. Create Directories & Set Restrictive Permissions
```bash
sudo mkdir -p /etc/pcwatch /var/lib/pcwatch /var/log/pcwatch
sudo chown root:pcwatch /etc/pcwatch
sudo chmod 0750 /etc/pcwatch
sudo chown -R pcwatch:pcwatch /var/lib/pcwatch /var/log/pcwatch
sudo chmod 0700 /var/lib/pcwatch /var/log/pcwatch
```

## 3. Install Binary & Unit File
```bash
sudo install -m 0755 pcwatch-agent /usr/local/bin/pcwatch-agent
sudo install -m 0644 pcwatch-agent.service /etc/systemd/system/pcwatch-agent.service
sudo systemctl daemon-reload
sudo systemctl enable --now pcwatch-agent.service
```

## 4. Verification & Diagnostics
```bash
sudo systemctl status pcwatch-agent.service
sudo journalctl -u pcwatch-agent.service -n 50 --no-pager
sudo -u pcwatch /usr/local/bin/pcwatch-agent validate-config
sudo -u pcwatch /usr/local/bin/pcwatch-agent collect-once
```

## 5. Stop & Removal
```bash
sudo systemctl disable --now pcwatch-agent.service
sudo rm -f /etc/systemd/system/pcwatch-agent.service /usr/local/bin/pcwatch-agent
sudo systemctl daemon-reload
```
