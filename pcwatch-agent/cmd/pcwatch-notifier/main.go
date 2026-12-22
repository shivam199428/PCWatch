//go:build windows

package main

import (
	"bufio"
	"flag"
	"fmt"
	"os"
	"strings"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	kernel32                 = windows.NewLazySystemDLL("kernel32.dll")
	procGetNamedPipeServerPI = kernel32.NewProc("GetNamedPipeServerProcessId")
)

func main() {
	pipeName := flag.String("pipe", "", "PCWatch named pipe path")
	seconds := flag.Int("seconds", 60, "Countdown seconds")
	flag.Parse()

	if *pipeName == "" || !strings.HasPrefix(*pipeName, `\\.\pipe\PCWatchNotify-`) {
		os.Exit(2)
	}

	f, err := os.Open(*pipeName)
	if err != nil {
		os.Exit(1)
	}
	defer f.Close()

	if err := verifyPipeServerIsLocalSystem(windows.Handle(f.Fd())); err != nil {
		fmt.Fprintf(os.Stderr, "security check failed: %v\n", err)
		os.Exit(3)
	}

	scanner := bufio.NewScanner(f)
	for scanner.Scan() {
		fmt.Printf("[PCWatch Countdown %ds] %s\n", *seconds, scanner.Text())
	}
}

func verifyPipeServerIsLocalSystem(hPipe windows.Handle) error {
	var pid uint32
	r1, _, err := procGetNamedPipeServerPI.Call(uintptr(hPipe), uintptr(unsafe.Pointer(&pid)))
	if r1 == 0 || pid == 0 {
		return fmt.Errorf("GetNamedPipeServerProcessId failed: %v", err)
	}
	hProc, err := windows.OpenProcess(windows.PROCESS_QUERY_LIMITED_INFORMATION, false, pid)
	if err != nil {
		return fmt.Errorf("OpenProcess(%d): %w", pid, err)
	}
	defer windows.CloseHandle(hProc)

	var tok windows.Token
	if err := windows.OpenProcessToken(hProc, windows.TOKEN_QUERY, &tok); err != nil {
		return fmt.Errorf("OpenProcessToken: %w", err)
	}
	defer tok.Close()

	tu, err := tok.GetTokenUser()
	if err != nil {
		return fmt.Errorf("GetTokenUser: %w", err)
	}
	systemSid, err := windows.CreateWellKnownSid(windows.WinLocalSystemSid)
	if err != nil {
		return err
	}
	if !windows.EqualSid(tu.User.Sid, systemSid) {
		return fmt.Errorf("pipe server SID %s is not NT AUTHORITY\\SYSTEM", tu.User.Sid.String())
	}
	return nil
}
