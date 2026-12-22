# PCWatch Windows Agent (Phase 5 — Monitoring Only)

Lightweight native Go (`1.27.5`) Windows Service monitoring agent for Windows 10/11 (`amd64`).

## Scope
- **Monitoring Only**: Collects hostname, OS version/edition/build/arch, hardware inventory (manufacturer, model, SMBIOS serial, BIOS), network interfaces, system boot time & uptime, CPU/RAM/disk metrics, and Session 0 active/disconnected session counts.
- **No Remote Power Execution**: Contains zero shutdown, restart, logoff, sleep, or arbitrary shell/PowerShell execution paths.
- **No Phase 7 Networking Yet**: Enrollment and heartbeat interfaces are typed stubs deferred to Phase 7.

## Build & Test
```powershell
go vet ./...
go test -v ./...
go build -trimpath -ldflags="-s -w" -o build\windows\pcwatch-agent.exe .\cmd\pcwatch-agent
```

## Diagnostic CLI Subcommands
- `pcwatch-agent.exe version`
- `pcwatch-agent.exe validate-config`
- `pcwatch-agent.exe collect-once`
