//go:build windows

package collectors

import (
	"bytes"
	"context"
	"fmt"
	"net"
	"os"
	"runtime"
	"strings"
	"sync"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

var (
	modKernel32               = windows.NewLazySystemDLL("kernel32.dll")
	modNtdll                  = windows.NewLazySystemDLL("ntdll.dll")
	modWtsapi32               = windows.NewLazySystemDLL("wtsapi32.dll")
	procGetTickCount64        = modKernel32.NewProc("GetTickCount64")
	procGetSystemTimes        = modKernel32.NewProc("GetSystemTimes")
	procGlobalMemoryStatusEx  = modKernel32.NewProc("GlobalMemoryStatusEx")
	procGetSystemFirmwareTbl  = modKernel32.NewProc("GetSystemFirmwareTable")
	procRtlGetVersion         = modNtdll.NewProc("RtlGetVersion")
	procWTSEnumerateSessionsW = modWtsapi32.NewProc("WTSEnumerateSessionsW")
	procWTSFreeMemory         = modWtsapi32.NewProc("WTSFreeMemory")
)

type memoryStatusEx struct {
	dwLength                uint32
	dwMemoryLoad            uint32
	ullTotalPhys            uint64
	ullAvailPhys            uint64
	ullTotalPageFile        uint64
	ullAvailPageFile        uint64
	ullTotalVirtual         uint64
	ullAvailVirtual         uint64
	ullAvailExtendedVirtual uint64
}

type osVersionInfoExW struct {
	dwOSVersionInfoSize uint32
	dwMajorVersion      uint32
	dwMinorVersion      uint32
	dwBuildNumber       uint32
	dwPlatformId        uint32
	szCSDVersion        [128]uint16
	wServicePackMajor   uint16
	wServicePackMinor   uint16
	wSuiteMask          uint16
	wProductType        byte
	wReserved           byte
}

type wtsSessionInfoW struct {
	SessionId      uint32
	WinStationName *uint16
	State          uint32
}

const (
	wtsActive       = 0
	wtsConnected    = 1
	wtsDisconnected = 4
)

type WindowsCollector struct {
	mu           sync.Mutex
	prevIdle     uint64
	prevKernel   uint64
	prevUser     uint64
	hasPrevCPU   bool
	cachedHW     *HardwareInfo
	cachedOS     *OsInfo
}

func NewWindowsCollector() *WindowsCollector {
	return &WindowsCollector{}
}

func (c *WindowsCollector) Collect(ctx context.Context, includeMetrics bool) (Snapshot, error) {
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

	snap.OS = c.collectOS()
	snap.Hardware = c.collectHardware()

	if err := ctx.Err(); err != nil {
		return snap, err
	}

	ifaces, err := collectNetworkInterfaces()
	if err != nil {
		snap.PartialErrors = append(snap.PartialErrors, fmt.Sprintf("network: %v", err))
	} else {
		snap.Interfaces = ifaces
	}

	uptime, err := collectUptime(now)
	if err != nil {
		snap.PartialErrors = append(snap.PartialErrors, fmt.Sprintf("uptime: %v", err))
	} else {
		snap.Uptime = uptime
	}

	sessions, err := collectSessions()
	if err != nil {
		snap.PartialErrors = append(snap.PartialErrors, fmt.Sprintf("sessions: %v", err))
	} else {
		snap.Sessions = sessions
	}

	if includeMetrics {
		if err := ctx.Err(); err != nil {
			return snap, err
		}
		snap.Metrics = c.collectMetrics(ctx, &snap.PartialErrors)
	}

	return snap, nil
}

func (c *WindowsCollector) collectOS() OsInfo {
	c.mu.Lock()
	if c.cachedOS != nil {
		osCopy := *c.cachedOS
		c.mu.Unlock()
		return osCopy
	}
	c.mu.Unlock()

	info := OsInfo{
		Family:       "WINDOWS",
		Name:         "Microsoft Windows",
		Architecture: runtime.GOARCH,
	}

	var ver osVersionInfoExW
	ver.dwOSVersionInfoSize = uint32(unsafe.Sizeof(ver))
	if r1, _, _ := procRtlGetVersion.Call(uintptr(unsafe.Pointer(&ver))); r1 == 0 {
		info.Version = fmt.Sprintf("%d.%d.%d", ver.dwMajorVersion, ver.dwMinorVersion, ver.dwBuildNumber)
		info.Build = fmt.Sprintf("%d", ver.dwBuildNumber)
		if ver.dwBuildNumber >= 22000 {
			info.Name = "Windows 11"
		} else if ver.dwMajorVersion == 10 {
			info.Name = "Windows 10"
		}
	}

	k, err := registry.OpenKey(registry.LOCAL_MACHINE, `SOFTWARE\Microsoft\Windows NT\CurrentVersion`, registry.QUERY_VALUE)
	if err == nil {
		defer k.Close()
		if edition, _, err := k.GetStringValue("EditionID"); err == nil && edition != "" {
			info.Edition = edition
		}
		if dispVer, _, err := k.GetStringValue("DisplayVersion"); err == nil && dispVer != "" {
			info.Version = fmt.Sprintf("%s (%s)", info.Version, dispVer)
		}
		if prodName, _, err := k.GetStringValue("ProductName"); err == nil && prodName != "" && info.Name == "Microsoft Windows" {
			info.Name = prodName
		}
	}

	c.mu.Lock()
	c.cachedOS = &info
	c.mu.Unlock()
	return info
}

func (c *WindowsCollector) collectHardware() HardwareInfo {
	c.mu.Lock()
	if c.cachedHW != nil {
		hwCopy := *c.cachedHW
		c.mu.Unlock()
		return hwCopy
	}
	c.mu.Unlock()

	var hw HardwareInfo
	k, err := registry.OpenKey(registry.LOCAL_MACHINE, `HARDWARE\DESCRIPTION\System\BIOS`, registry.QUERY_VALUE)
	if err == nil {
		defer k.Close()
		hw.Manufacturer, _, _ = k.GetStringValue("SystemManufacturer")
		hw.Model, _, _ = k.GetStringValue("SystemProductName")
		hw.BiosVendor, _, _ = k.GetStringValue("BIOSVendor")
		hw.BiosVersion, _, _ = k.GetStringValue("BIOSVersion")
	}

	if serial := readSmbiosSerial(); serial != "" {
		hw.SerialNumber = serial
	}

	c.mu.Lock()
	c.cachedHW = &hw
	c.mu.Unlock()
	return hw
}

// readSmbiosSerial parses SMBIOS Type 1 (System Information) Serial Number via GetSystemFirmwareTable('RSMB').
func readSmbiosSerial() string {
	const rsmb = 0x52534D42 // 'RSMB'
	size, _, _ := procGetSystemFirmwareTbl.Call(uintptr(rsmb), 0, 0, 0)
	if size == 0 || size > 1024*1024 {
		return ""
	}
	buf := make([]byte, size)
	n, _, _ := procGetSystemFirmwareTbl.Call(uintptr(rsmb), 0, uintptr(unsafe.Pointer(&buf[0])), size)
	if n < 8 {
		return ""
	}
	data := buf[8:n] // Skip RawSMBIOSData 8-byte header
	i := 0
	for i+4 <= len(data) {
		tblType := data[i]
		tblLen := int(data[i+1])
		if tblLen < 4 || i+tblLen > len(data) {
			break
		}
		if tblType == 1 && tblLen > 7 {
			serialIdx := int(data[i+7])
			if serialIdx > 0 {
				return extractSmbiosString(data[i+tblLen:], serialIdx)
			}
			return ""
		}
		// Advance past unformatted string section (double-null terminated)
		j := i + tblLen
		for j+1 < len(data) {
			if data[j] == 0 && data[j+1] == 0 {
				j += 2
				break
			}
			j++
		}
		i = j
	}
	return ""
}

func extractSmbiosString(section []byte, oneBasedIdx int) string {
	idx := 1
	start := 0
	for start < len(section) {
		if section[start] == 0 {
			break
		}
		end := bytes.IndexByte(section[start:], 0)
		if end < 0 {
			break
		}
		if idx == oneBasedIdx {
			s := strings.TrimSpace(string(section[start : start+end]))
			if strings.EqualFold(s, "To be filled by O.E.M.") || strings.EqualFold(s, "Default string") {
				return ""
			}
			return s
		}
		start += end + 1
		idx++
	}
	return ""
}

func collectNetworkInterfaces() ([]NetworkInterfaceInfo, error) {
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

func collectUptime(now time.Time) (UptimeInfo, error) {
	ms, _, callErr := procGetTickCount64.Call()
	if ms == 0 && callErr != nil && callErr != windows.ERROR_SUCCESS {
		return UptimeInfo{}, callErr
	}
	uptimeSec := int64(ms / 1000)
	bootTime := now.Add(-time.Duration(uptimeSec) * time.Second).UTC()
	return UptimeInfo{
		BootTimeUTC: bootTime,
		UptimeSec:   uptimeSec,
	}, nil
}

func collectSessions() (SessionSummary, error) {
	var pSessions *wtsSessionInfoW
	var count uint32
	r1, _, callErr := procWTSEnumerateSessionsW.Call(
		0, // WTS_CURRENT_SERVER_HANDLE
		0,
		1,
		uintptr(unsafe.Pointer(&pSessions)),
		uintptr(unsafe.Pointer(&count)),
	)
	if r1 == 0 {
		return SessionSummary{}, fmt.Errorf("WTSEnumerateSessionsW: %w", callErr)
	}
	defer procWTSFreeMemory.Call(uintptr(unsafe.Pointer(pSessions)))

	var summary SessionSummary
	sessions := unsafe.Slice(pSessions, count)
	for _, s := range sessions {
		if s.SessionId == 0 {
			continue // Skip Session 0 services session
		}
		summary.TotalSessions++
		switch s.State {
		case wtsActive, wtsConnected:
			summary.ActiveCount++
		case wtsDisconnected:
			summary.DisconnectedCount++
		}
	}
	return summary, nil
}

func (c *WindowsCollector) collectMetrics(ctx context.Context, partialErrors *[]string) MetricsInfo {
	var m MetricsInfo

	if cpuPct, err := c.sampleCPU(ctx); err != nil {
		*partialErrors = append(*partialErrors, fmt.Sprintf("cpu: %v", err))
	} else {
		m.CPUPercent = &cpuPct
	}

	if ramPct, err := readRAMPercent(); err != nil {
		*partialErrors = append(*partialErrors, fmt.Sprintf("ram: %v", err))
	} else {
		m.RAMPercent = &ramPct
	}

	if diskPct, err := readSystemDiskPercent(); err != nil {
		*partialErrors = append(*partialErrors, fmt.Sprintf("disk: %v", err))
	} else {
		m.DiskPercent = &diskPct
	}

	return m
}

func (c *WindowsCollector) sampleCPU(ctx context.Context) (float64, error) {
	idle1, kernel1, user1, err := getSystemTimesRaw()
	if err != nil {
		return 0, err
	}

	c.mu.Lock()
	hasPrev := c.hasPrevCPU
	prevIdle, prevKernel, prevUser := c.prevIdle, c.prevKernel, c.prevUser
	c.mu.Unlock()

	if !hasPrev {
		select {
		case <-ctx.Done():
			return 0, ctx.Err()
		case <-time.After(150 * time.Millisecond):
		}
		idle2, kernel2, user2, err := getSystemTimesRaw()
		if err != nil {
			return 0, err
		}
		c.mu.Lock()
		c.prevIdle, c.prevKernel, c.prevUser = idle2, kernel2, user2
		c.hasPrevCPU = true
		c.mu.Unlock()
		return computeCPUPercent(idle1, kernel1, user1, idle2, kernel2, user2), nil
	}

	c.mu.Lock()
	c.prevIdle, c.prevKernel, c.prevUser = idle1, kernel1, user1
	c.mu.Unlock()
	return computeCPUPercent(prevIdle, prevKernel, prevUser, idle1, kernel1, user1), nil
}

func getSystemTimesRaw() (uint64, uint64, uint64, error) {
	var idle, kernel, user windows.Filetime
	r1, _, callErr := procGetSystemTimes.Call(
		uintptr(unsafe.Pointer(&idle)),
		uintptr(unsafe.Pointer(&kernel)),
		uintptr(unsafe.Pointer(&user)),
	)
	if r1 == 0 {
		return 0, 0, 0, fmt.Errorf("GetSystemTimes: %w", callErr)
	}
	return filetimeToUint64(idle), filetimeToUint64(kernel), filetimeToUint64(user), nil
}

func filetimeToUint64(ft windows.Filetime) uint64 {
	return (uint64(ft.HighDateTime) << 32) | uint64(ft.LowDateTime)
}

func computeCPUPercent(idle1, kernel1, user1, idle2, kernel2, user2 uint64) float64 {
	idleDelta := idle2 - idle1
	totalDelta := (kernel2 - kernel1) + (user2 - user1)
	if totalDelta == 0 {
		return 0
	}
	busy := float64(totalDelta-idleDelta) / float64(totalDelta) * 100.0
	if busy < 0 {
		return 0
	}
	if busy > 100 {
		return 100
	}
	return float64(int(busy*10)) / 10.0
}

func readRAMPercent() (float64, error) {
	var ms memoryStatusEx
	ms.dwLength = uint32(unsafe.Sizeof(ms))
	r1, _, callErr := procGlobalMemoryStatusEx.Call(uintptr(unsafe.Pointer(&ms)))
	if r1 == 0 {
		return 0, fmt.Errorf("GlobalMemoryStatusEx: %w", callErr)
	}
	if ms.ullTotalPhys == 0 {
		return 0, nil
	}
	used := float64(ms.ullTotalPhys-ms.ullAvailPhys) / float64(ms.ullTotalPhys) * 100.0
	return float64(int(used*10)) / 10.0, nil
}

func readSystemDiskPercent() (float64, error) {
	drive := os.Getenv("SystemDrive")
	if drive == "" {
		drive = "C:"
	}
	rootPtr, err := windows.UTF16PtrFromString(drive + `\`)
	if err != nil {
		return 0, err
	}
	var freeBytesAvail, totalBytes, totalFreeBytes uint64
	if err := windows.GetDiskFreeSpaceEx(rootPtr, &freeBytesAvail, &totalBytes, &totalFreeBytes); err != nil {
		return 0, fmt.Errorf("GetDiskFreeSpaceEx: %w", err)
	}
	if totalBytes == 0 {
		return 0, nil
	}
	used := float64(totalBytes-totalFreeBytes) / float64(totalBytes) * 100.0
	return float64(int(used*10)) / 10.0, nil
}
