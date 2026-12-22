package agent_test

import (
	"encoding/json"
	"testing"
	"time"

	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/collectors"
)

func TestLinuxOsReleaseParsingForSupportedDistros(t *testing.T) {
	ubuntu := `PRETTY_NAME="Ubuntu 24.04.1 LTS"
NAME="Ubuntu"
VERSION_ID="24.04"
`
	u := collectors.ParseOsRelease(ubuntu, "amd64", "6.8.0-45-generic")
	if u.Family != "LINUX" || u.Name != "Ubuntu 24.04.1 LTS" || u.Version != "24.04" || u.Build != "6.8.0-45-generic" {
		t.Fatalf("unexpected Ubuntu parse: %+v", u)
	}

	alma := `NAME="AlmaLinux"
VERSION_ID="10.0"
PRETTY_NAME="AlmaLinux 10.0 (Purple Lion)"
`
	a := collectors.ParseOsRelease(alma, "amd64", "6.12.0-1.el10.x86_64")
	if a.Family != "LINUX" || a.Name != "AlmaLinux 10.0 (Purple Lion)" || a.Version != "10.0" {
		t.Fatalf("unexpected AlmaLinux parse: %+v", a)
	}

	debian := `PRETTY_NAME="Debian GNU/Linux 12 (bookworm)"
NAME="Debian GNU/Linux"
VERSION_ID="12"
`
	d := collectors.ParseOsRelease(debian, "arm64", "6.1.0-26-arm64")
	if d.Family != "LINUX" || d.Version != "12" || d.Architecture != "arm64" {
		t.Fatalf("unexpected Debian parse: %+v", d)
	}
}

func TestLinuxProcParsersAndPseudoFsFiltering(t *testing.T) {
	now := time.Date(2026, 12, 21, 12, 0, 0, 0, time.UTC)
	up, err := collectors.ParseProcUptime("86400.75 172000.00\n", now)
	if err != nil {
		t.Fatalf("ParseProcUptime failed: %v", err)
	}
	if up.UptimeSec != 86400 || !up.BootTimeUTC.Equal(now.Add(-24*time.Hour)) {
		t.Fatalf("unexpected uptime: %+v", up)
	}

	if _, err := collectors.ParseProcUptime("not-a-number", now); err == nil {
		t.Fatal("expected invalid /proc/uptime to fail")
	}

	s1, err := collectors.ParseProcStatCPU("cpu  1000 0 500 8000 500 0 0 0 0 0\n")
	if err != nil {
		t.Fatal(err)
	}
	s2, err := collectors.ParseProcStatCPU("cpu  1200 0 600 8600 600 0 0 0 0 0\n")
	if err != nil {
		t.Fatal(err)
	}
	cpuPct := collectors.ComputeLinuxCPUPercent(s1, s2)
	if cpuPct != 30.0 {
		t.Fatalf("expected 30.0%% CPU, got %.1f%%", cpuPct)
	}

	meminfo := "MemTotal:       16384000 kB\nMemFree:         2000000 kB\nMemAvailable:    8192000 kB\n"
	ramPct, err := collectors.ParseProcMeminfoPercent(meminfo)
	if err != nil || ramPct != 50.0 {
		t.Fatalf("expected 50.0%% RAM, got %.1f%% (err=%v)", ramPct, err)
	}

	mounts := `proc /proc proc rw,nosuid,nodev,noexec,relatime 0 0
sysfs /sys sysfs rw,nosuid,nodev,noexec,relatime 0 0
tmpfs /run tmpfs rw,nosuid,nodev,size=1600M 0 0
devtmpfs /dev devtmpfs rw,nosuid,size=8000M 0 0
cgroup2 /sys/fs/cgroup cgroup2 rw,nosuid,nodev,noexec 0 0
overlay /var/lib/docker/overlay2 overlay rw 0 0
/dev/nvme0n1p2 / ext4 rw,relatime 0 0
/dev/nvme0n1p1 /boot/efi vfat rw,relatime 0 0
`
	realMounts := collectors.FilterRealLinuxMounts(mounts)
	if len(realMounts) != 2 || realMounts[0] != "/" || realMounts[1] != "/boot/efi" {
		t.Fatalf("expected only real mounts [/ /boot/efi], got %v", realMounts)
	}
}

func TestCrossPlatformSnapshotContractCompatibility(t *testing.T) {
	cpu := 12.5
	ram := 45.0
	disk := 30.2
	linuxSnap := collectors.Snapshot{
		CollectedAtUTC: time.Now().UTC(),
		Hostname:       "linux-node-01",
		OS: collectors.OsInfo{
			Family:       "LINUX",
			Name:         "Ubuntu 24.04.1 LTS",
			Version:      "24.04",
			Build:        "6.8.0-45-generic",
			Architecture: "amd64",
		},
		Uptime: collectors.UptimeInfo{
			BootTimeUTC: time.Now().UTC().Add(-2 * time.Hour),
			UptimeSec:   7200,
		},
		Metrics: collectors.MetricsInfo{
			CPUPercent:  &cpu,
			RAMPercent:  &ram,
			DiskPercent: &disk,
		},
	}

	raw, err := json.Marshal(linuxSnap)
	if err != nil {
		t.Fatal(err)
	}
	var decoded collectors.Snapshot
	if err := json.Unmarshal(raw, &decoded); err != nil {
		t.Fatal(err)
	}
	if decoded.OS.Family != "LINUX" || decoded.Uptime.UptimeSec != 7200 {
		t.Fatalf("unexpected decoded snapshot: %+v", decoded)
	}
}
