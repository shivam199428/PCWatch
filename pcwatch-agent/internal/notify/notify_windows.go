//go:build windows

package notify

import (
	"context"
	"fmt"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	wtsapi32                     = windows.NewLazySystemDLL("wtsapi32.dll")
	procWTSEnumerateSessionsW    = wtsapi32.NewProc("WTSEnumerateSessionsW")
	procWTSFreeMemory            = wtsapi32.NewProc("WTSFreeMemory")
	procWTSQueryUserToken        = wtsapi32.NewProc("WTSQueryUserToken")
	procWTSSendMessageW          = wtsapi32.NewProc("WTSSendMessageW")
	kernel32                     = windows.NewLazySystemDLL("kernel32.dll")
	procCreateNamedPipeW         = kernel32.NewProc("CreateNamedPipeW")
	procConnectNamedPipe         = kernel32.NewProc("ConnectNamedPipe")
)

const (
	wtsActive                uint32 = 0
	pipeAccessOutbound       uint32 = 0x00000002
	pipeTypeByte             uint32 = 0x00000000
	pipeWait                 uint32 = 0x00000000
)

type wtsSessionInfo struct {
	SessionID      uint32
	WinStationName *uint16
	State          uint32
}

type WindowsNotifier struct {
	logger       *slog.Logger
	notifierPath string
}

func NewNotifier(logger *slog.Logger) Notifier {
	exe, _ := os.Executable()
	notifierPath := filepath.Join(filepath.Dir(exe), "pcwatch-notifier.exe")
	return &WindowsNotifier{
		logger:       logger,
		notifierPath: notifierPath,
	}
}

func (n *WindowsNotifier) NotifyCountdown(ctx context.Context, commandID string, operation string, gracePeriodSec int, reason string) {
	msg := fmt.Sprintf("PCWatch: System %s scheduled in %d seconds.\nReason: %s\nCommand: %s",
		operation, gracePeriodSec, reason, commandID)

	go func() {
		sessions := enumerateActiveSessions()
		for _, sid := range sessions {
			if n.tryLaunchSessionNotifier(ctx, sid, msg, gracePeriodSec) {
				continue
			}
			// Fallback for custom service account (no SeTcbPrivilege) or missing notifier binary:
			// asynchronous non-blocking WTSSendMessageW warning.
			sendWTSMessageNonBlocking(sid, "PCWatch Power Management", msg, 10)
		}
	}()
}

func enumerateActiveSessions() []uint32 {
	var pSessionInfo uintptr
	var count uint32
	r1, _, _ := procWTSEnumerateSessionsW.Call(
		0, // WTS_CURRENT_SERVER_HANDLE
		0,
		1,
		uintptr(unsafe.Pointer(&pSessionInfo)),
		uintptr(unsafe.Pointer(&count)),
	)
	if r1 == 0 || pSessionInfo == 0 {
		return nil
	}
	defer procWTSFreeMemory.Call(pSessionInfo)

	var active []uint32
	size := unsafe.Sizeof(wtsSessionInfo{})
	for i := uint32(0); i < count; i++ {
		info := (*wtsSessionInfo)(unsafe.Pointer(pSessionInfo + uintptr(i)*size))
		if info.State == wtsActive && info.SessionID != 0 {
			active = append(active, info.SessionID)
		}
	}
	return active
}

func (n *WindowsNotifier) tryLaunchSessionNotifier(ctx context.Context, sessionID uint32, message string, graceSec int) bool {
	if _, err := os.Stat(n.notifierPath); err != nil {
		return false
	}
	var userToken windows.Token
	r1, _, _ := procWTSQueryUserToken.Call(uintptr(sessionID), uintptr(unsafe.Pointer(&userToken)))
	if r1 == 0 || userToken == 0 {
		return false
	}
	defer userToken.Close()

	// Build session-scoped read-only named pipe with explicit DACL:
	// GENERIC_ALL for NT AUTHORITY\SYSTEM, GENERIC_READ for target user SID.
	userTokInfo, err := userToken.GetTokenUser()
	if err != nil {
		return false
	}
	sddl := fmt.Sprintf("D:(A;;GA;;;SY)(A;;GR;;;%s)", userTokInfo.User.Sid.String())
	sd, err := windows.SecurityDescriptorFromString(sddl)
	if err != nil {
		return false
	}
	sa := windows.SecurityAttributes{
		Length:             uint32(unsafe.Sizeof(windows.SecurityAttributes{})),
		SecurityDescriptor: sd,
		InheritHandle:      0,
	}

	pipeName := fmt.Sprintf(`\\.\pipe\PCWatchNotify-%d`, sessionID)
	pipePtr, err := syscall.UTF16PtrFromString(pipeName)
	if err != nil {
		return false
	}
	hPipe, _, _ := procCreateNamedPipeW.Call(
		uintptr(unsafe.Pointer(pipePtr)),
		uintptr(pipeAccessOutbound),
		uintptr(pipeTypeByte|pipeWait),
		1,
		4096,
		0,
		0,
		uintptr(unsafe.Pointer(&sa)),
	)
	if windows.Handle(hPipe) == windows.InvalidHandle {
		return false
	}

	cmdLine := fmt.Sprintf(`"%s" -pipe "%s" -seconds %d`, n.notifierPath, pipeName, graceSec)
	cmdLinePtr, err := syscall.UTF16PtrFromString(cmdLine)
	if err != nil {
		windows.CloseHandle(windows.Handle(hPipe))
		return false
	}
	var si windows.StartupInfo
	si.Cb = uint32(unsafe.Sizeof(si))
	desktop, _ := syscall.UTF16PtrFromString(`winsta0\default`)
	si.Desktop = desktop
	var pi windows.ProcessInformation

	err = windows.CreateProcessAsUser(
		userToken,
		nil,
		cmdLinePtr,
		nil,
		nil,
		false,
		windows.CREATE_NO_WINDOW,
		nil,
		nil,
		&si,
		&pi,
	)
	if err != nil {
		windows.CloseHandle(windows.Handle(hPipe))
		if n.logger != nil {
			n.logger.Debug("CreateProcessAsUser failed, falling back to WTSSendMessageW", "sessionId", sessionID, "error", err.Error())
		}
		return false
	}
	windows.CloseHandle(pi.Thread)
	windows.CloseHandle(pi.Process)

	go func() {
		defer windows.CloseHandle(windows.Handle(hPipe))
		procConnectNamedPipe.Call(hPipe, 0)
		f := os.NewFile(hPipe, pipeName)
		if f != nil {
			_, _ = f.WriteString(strings.ReplaceAll(message, "\n", " | ") + "\n")
		}
		select {
		case <-ctx.Done():
		case <-time.After(time.Duration(graceSec+5) * time.Second):
		}
	}()
	return true
}

func sendWTSMessageNonBlocking(sessionID uint32, title string, message string, timeoutSec uint32) {
	titlePtr, err1 := syscall.UTF16PtrFromString(title)
	msgPtr, err2 := syscall.UTF16PtrFromString(message)
	if err1 != nil || err2 != nil {
		return
	}
	var resp uint32
	procWTSSendMessageW.Call(
		0, // WTS_CURRENT_SERVER_HANDLE
		uintptr(sessionID),
		uintptr(unsafe.Pointer(titlePtr)),
		uintptr(len(title)*2),
		uintptr(unsafe.Pointer(msgPtr)),
		uintptr(len(message)*2),
		0x00000030, // MB_OK | MB_ICONWARNING
		uintptr(timeoutSec),
		uintptr(unsafe.Pointer(&resp)),
		0, // bWait = FALSE (non-blocking)
	)
}
