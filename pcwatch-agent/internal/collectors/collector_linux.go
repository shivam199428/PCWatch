//go:build linux

package collectors

import (
	"context"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"time"

	"golang.org/x/sys/unix"
)

type LinuxCollector struct {
	mu         sync.Mutex
	prevCPU    ProcStatSample
	hasPrevCPU bool
	cachedOS   *OsInfo
	cachedHW   *HardwareInfo
}

func NewLinuxCollector() *LinuxCollector {
	return &LinuxCollector{}
}

func (c *LinuxCollector) Collect(ctx context.Context, includeMetrics bool) (Snapshot, error) {
	now := time.Now().UTC()
	snap := Snapshot{
		CollectedAtUTC: now,
	}

	if err := ctx.Err(); err != nil {
		return snap, err
	}

	hostname, err := os.Hostname()
	if err != nil {
		snap.PartialErrors = append(snap.PartialErrors, fmt.Sprintf("hostname: %v", err))
	} else {
		snap.Hostname = hostname
	}

	snap.OS = c.collectOS(&snap.PartialErrors)
	snap.Hardware = c.collectHardware()

	if err := ctx.Err(); err != nil {
		return snap, err
	}

	ifaces, err := collectLinuxNetworkInterfaces()
	if err != nil {
		snap.PartialErrors = append(snap.PartialErrors, fmt.Sprintf("network: %v", err))
	} else {
		snap.Interfaces = ifaces
	}

	uptimeData, err := os.ReadFile("/proc/uptime")
	if err != nil {
		snap.PartialErrors = append(snap.PartialErrors, fmt.Sprintf("uptime: %v", err))
	} else if up, err := ParseProcUptime(string(uptimeData), now); err != nil {
		snap.PartialErrors = append(snap.PartialErrors, fmt.Sprintf("uptime: %v", err))
	} else {
		snap.Uptime = up
	}

	snap.Sessions = collectLinuxSessions()

	if includeMetrics {
		if err := ctx.Err(); err != nil {
			return snap, err
		}
		snap.Metrics = c.collectMetrics(ctx, &snap.PartialErrors)
	}

	return snap, nil
}

func (c *LinuxCollector) collectOS(partialErrors *[]string) OsInfo {
	c.mu.Lock()
	if c.cachedOS != nil {
		osCopy := *c.cachedOS
		c.mu.Unlock()
		return osCopy
	}
	c.mu.Unlock()

	var uts unix.Utsname
	var kernelRelease string
	if err := unix.Uname(&uts); err == nil {
		kernelRelease = unix.ByteSliceToString(uts.Release[:])
	}

	osRelBytes, err := os.ReadFile("/etc/os-release")
	if err != nil {
		*partialErrors = append(*partialErrors, fmt.Sprintf("os-release: %v", err))
	}
	info := ParseOsRelease(string(osRelBytes), runtime.GOARCH, kernelRelease)

	c.mu.Lock()
	c.cachedOS = &info
	c.mu.Unlock()
	return info
}

func (c *LinuxCollector) collectHardware() HardwareInfo {
	c.mu.Lock()
	if c.cachedHW != nil {
		hwCopy := *c.cachedHW
		c.mu.Unlock()
		return hwCopy
	}
	c.mu.Unlock()

	// Read-only sysfs DMI attributes; inaccessible fields (e.g., product_serial for non-root)
	// are gracefully left empty without failing collection.
	hw := HardwareInfo{
		Manufacturer: readTrimmedFile("/sys/class/dmi/id/sys_vendor"),
		Model:        readTrimmedFile("/sys/class/dmi/id/product_name"),
		SerialNumber: readTrimmedFile("/sys/class/dmi/id/product_serial"),
		BiosVendor:   readTrimmedFile("/sys/class/dmi/id/bios_vendor"),
		BiosVersion:  readTrimmedFile("/sys/class/dmi/id/bios_version"),
	}

	c.mu.Lock()
	c.cachedHW = &hw
	c.mu.Unlock()
	return hw
}

func readTrimmedFile(path string) string {
	b, err := os.ReadFile(path)
	if err != nil {
		return ""
	}
	s := strings.TrimSpace(string(b))
	if strings.EqualFold(s, "To be filled by O.E.M.") || strings.EqualFold(s, "Default string") {
		return ""
	}
	return s
}

func collectLinuxNetworkInterfaces() ([]NetworkInterfaceInfo, error) {
	ifaces, err := net.Interfaces()
	if err != nil {
		return nil, err
	}
	result := make([]NetworkInterfaceInfo, 0, len(ifaces))
	for _, iface := range ifaces {
		if iface.Flags&net.FlagLoopback != 0 {
			continue
		}
		info := NetworkInterfaceInfo{
			Name:       iface.Name,
			MacAddress: iface.HardwareAddr.String(),
			Up:         iface.Flags&net.FlagUp != 0,
		}
		addrs, err := iface.Addrs()
		if err == nil {
			for _, addr := range addrs {
				ipNet, ok := addr.(*net.IPNet)
				if !ok {
					continue
				}
				if v4 := ipNet.IP.To4(); v4 != nil {
					info.IPv4Addrs = append(info.IPv4Addrs, v4.String())
				} else if ipNet.IP.To16() != nil {
					info.IPv6Addrs = append(info.IPv6Addrs, ipNet.IP.String())
				}
			}
		}
		result = append(result, info)
	}
	return result, nil
}

func collectLinuxSessions() SessionSummary {
	entries, err := os.ReadDir("/run/systemd/sessions")
	if err != nil {
		return SessionSummary{}
	}
	var summary SessionSummary
	for _, e := range entries {
		if e.IsDir() || strings.HasSuffix(e.Name(), ".ref") {
			continue
		}
		data, err := os.ReadFile(filepath.Join("/run/systemd/sessions", e.Name()))
		if err != nil {
			continue
		}
		summary.TotalSessions++
		text := string(data)
		if strings.Contains(text, "STATE=active") || strings.Contains(text, "STATE=online") {
			summary.ActiveCount++
		} else if strings.Contains(text, "STATE=closing") {
			summary.DisconnectedCount++
		}
	}
	return summary
}

func (c *LinuxCollector) collectMetrics(ctx context.Context, partialErrors *[]string) MetricsInfo {
	var m MetricsInfo

	if cpuPct, err := c.sampleCPU(ctx); err != nil {
		*partialErrors = append(*partialErrors, fmt.Sprintf("cpu: %v", err))
	} else {
		m.CPUPercent = &cpuPct
	}

	if memData, err := os.ReadFile("/proc/meminfo"); err != nil {
		*partialErrors = append(*partialErrors, fmt.Sprintf("ram: %v", err))
	} else if ramPct, err := ParseProcMeminfoPercent(string(memData)); err != nil {
		*partialErrors = append(*partialErrors, fmt.Sprintf("ram: %v", err))
	} else {
		m.RAMPercent = &ramPct
	}

	if diskPct, err := readLinuxDiskPercent(); err != nil {
		*partialErrors = append(*partialErrors, fmt.Sprintf("disk: %v", err))
	} else {
		m.DiskPercent = &diskPct
	}

	return m
}

func (c *LinuxCollector) sampleCPU(ctx context.Context) (float64, error) {
	b1, err := os.ReadFile("/proc/stat")
	if err != nil {
		return 0, err
	}
	s1, err := ParseProcStatCPU(string(b1))
	if err != nil {
		return 0, err
	}

	c.mu.Lock()
	hasPrev := c.hasPrevCPU
	prev := c.prevCPU
	c.mu.Unlock()

	if !hasPrev {
		select {
		case <-ctx.Done():
			return 0, ctx.Err()
		case <-time.After(150 * time.Millisecond):
		}
		b2, err := os.ReadFile("/proc/stat")
		if err != nil {
			return 0, err
		}
		s2, err := ParseProcStatCPU(string(b2))
		if err != nil {
			return 0, err
		}
		c.mu.Lock()
		c.prevCPU = s2
		c.hasPrevCPU = true
		c.mu.Unlock()
		return ComputeLinuxCPUPercent(s1, s2), nil
	}

	c.mu.Lock()
	c.prevCPU = s1
	c.mu.Unlock()
	return ComputeLinuxCPUPercent(prev, s1), nil
}

func readLinuxDiskPercent() (float64, error) {
	mountsData, err := os.ReadFile("/proc/mounts")
	var mountPoints []string
	if err == nil {
		mountPoints = FilterRealLinuxMounts(string(mountsData))
	}
	if len(mountPoints) == 0 {
		mountPoints = []string{"/"}
	}

	var totalBytes, availBytes uint64
	for _, mp := range mountPoints {
		var st unix.Statfs_t
		if err := unix.Statfs(mp, &st); err != nil {
			continue
		}
		if st.Blocks == 0 {
			continue
		}
		totalBytes += st.Blocks * uint64(st.Bsize)
		availBytes += st.Bfree * uint64(st.Bsize)
		break // Primary root/first real mount for normalized single-disk %
	}
	if totalBytes == 0 {
		return 0, fmt.Errorf("no accessible real filesystem found")
	}
	used := float64(totalBytes-availBytes) / float64(totalBytes) * 100.0
	return float64(int(used*10)) / 10.0, nil
}
