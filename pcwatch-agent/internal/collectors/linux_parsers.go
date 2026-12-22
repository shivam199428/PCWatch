package collectors

import (
	"fmt"
	"strconv"
	"strings"
	"time"
)

var excludedLinuxFsTypes = map[string]bool{
	"proc":       true,
	"sysfs":      true,
	"tmpfs":      true,
	"devtmpfs":   true,
	"devpts":     true,
	"cgroup":     true,
	"cgroup2":    true,
	"overlay":    true,
	"squashfs":   true,
	"securityfs": true,
	"debugfs":    true,
	"tracefs":    true,
	"pstore":     true,
	"autofs":     true,
	"mqueue":     true,
	"hugetlbfs":  true,
	"fusectl":    true,
	"configfs":   true,
	"binfmt_misc": true,
}

func ParseOsRelease(content string, arch string, kernelRelease string) OsInfo {
	info := OsInfo{
		Family:       "LINUX",
		Name:         "Linux",
		Architecture: arch,
		Build:        kernelRelease,
	}
	var prettyName, name, versionID, version string
	for _, rawLine := range strings.Split(content, "\n") {
		line := strings.TrimSpace(rawLine)
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		k, v, ok := strings.Cut(line, "=")
		if !ok {
			continue
		}
		v = strings.Trim(v, `"'`)
		switch k {
		case "NAME":
			name = v
		case "PRETTY_NAME":
			prettyName = v
		case "VERSION_ID":
			versionID = v
		case "VERSION":
			version = v
		}
	}
	if prettyName != "" {
		info.Name = prettyName
	} else if name != "" {
		info.Name = name
	}
	if versionID != "" {
		info.Version = versionID
	} else if version != "" {
		info.Version = version
	}
	return info
}

func ParseProcUptime(content string, now time.Time) (UptimeInfo, error) {
	fields := strings.Fields(content)
	if len(fields) == 0 {
		return UptimeInfo{}, fmt.Errorf("empty /proc/uptime")
	}
	secFloat, err := strconv.ParseFloat(fields[0], 64)
	if err != nil || secFloat < 0 {
		return UptimeInfo{}, fmt.Errorf("invalid /proc/uptime value %q", fields[0])
	}
	uptimeSec := int64(secFloat)
	bootTime := now.Add(-time.Duration(uptimeSec) * time.Second).UTC()
	return UptimeInfo{
		BootTimeUTC: bootTime,
		UptimeSec:   uptimeSec,
	}, nil
}

type ProcStatSample struct {
	Idle  uint64
	Total uint64
}

func ParseProcStatCPU(content string) (ProcStatSample, error) {
	for _, rawLine := range strings.Split(content, "\n") {
		line := strings.TrimSpace(rawLine)
		if strings.HasPrefix(line, "cpu ") {
			fields := strings.Fields(line)
			if len(fields) < 5 {
				return ProcStatSample{}, fmt.Errorf("unexpected cpu line in /proc/stat")
			}
			var total uint64
			var idle uint64
			for i := 1; i < len(fields); i++ {
				v, err := strconv.ParseUint(fields[i], 10, 64)
				if err != nil {
					return ProcStatSample{}, fmt.Errorf("parse /proc/stat field: %w", err)
				}
				total += v
				// field 4 = idle, field 5 = iowait
				if i == 4 || i == 5 {
					idle += v
				}
			}
			return ProcStatSample{Idle: idle, Total: total}, nil
		}
	}
	return ProcStatSample{}, fmt.Errorf("missing aggregate cpu line in /proc/stat")
}

func ComputeLinuxCPUPercent(prev, curr ProcStatSample) float64 {
	if curr.Total <= prev.Total {
		return 0
	}
	totalDelta := curr.Total - prev.Total
	idleDelta := uint64(0)
	if curr.Idle > prev.Idle {
		idleDelta = curr.Idle - prev.Idle
	}
	if idleDelta >= totalDelta {
		return 0
	}
	busy := float64(totalDelta-idleDelta) / float64(totalDelta) * 100.0
	return float64(int(busy*10)) / 10.0
}

func ParseProcMeminfoPercent(content string) (float64, error) {
	var totalKB, availKB uint64
	var hasTotal, hasAvail bool
	for _, rawLine := range strings.Split(content, "\n") {
		fields := strings.Fields(rawLine)
		if len(fields) < 2 {
			continue
		}
		switch fields[0] {
		case "MemTotal:":
			v, err := strconv.ParseUint(fields[1], 10, 64)
			if err == nil {
				totalKB = v
				hasTotal = true
			}
		case "MemAvailable:":
			v, err := strconv.ParseUint(fields[1], 10, 64)
			if err == nil {
				availKB = v
				hasAvail = true
			}
		}
	}
	if !hasTotal || !hasAvail || totalKB == 0 {
		return 0, fmt.Errorf("missing MemTotal or MemAvailable in /proc/meminfo")
	}
	if availKB > totalKB {
		availKB = totalKB
	}
	used := float64(totalKB-availKB) / float64(totalKB) * 100.0
	return float64(int(used*10)) / 10.0, nil
}

func IsExcludedLinuxFilesystem(fsType string) bool {
	return excludedLinuxFsTypes[strings.ToLower(strings.TrimSpace(fsType))]
}

func FilterRealLinuxMounts(procMounts string) []string {
	var mounts []string
	seen := make(map[string]bool)
	for _, rawLine := range strings.Split(procMounts, "\n") {
		fields := strings.Fields(rawLine)
		if len(fields) < 3 {
			continue
		}
		mountPoint := fields[1]
		fsType := fields[2]
		if IsExcludedLinuxFilesystem(fsType) {
			continue
		}
		if !seen[mountPoint] {
			seen[mountPoint] = true
			mounts = append(mounts, mountPoint)
		}
	}
	return mounts
}
