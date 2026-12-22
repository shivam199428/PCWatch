//go:build windows

package persistence

import (
	"fmt"
	"os"
	"path/filepath"
	"unsafe"

	"golang.org/x/sys/windows"
)

const (
	movefileReplaceExisting = 0x00000001
	movefileWriteThrough    = 0x00000008
)

var (
	modKernel32   = windows.NewLazySystemDLL("kernel32.dll")
	procMoveFileEx = modKernel32.NewProc("MoveFileExW")
)

func writeBytesAtomic(dstPath string, data []byte) error {
	dir := filepath.Dir(dstPath)
	if err := EnsureSecureDir(dir); err != nil {
		return err
	}

	tmpFile, err := os.CreateTemp(dir, ".pcwatch-tmp-*")
	if err != nil {
		return fmt.Errorf("create temp file: %w", err)
	}
	tmpPath := tmpFile.Name()
	cleanupTmp := true
	defer func() {
		if cleanupTmp {
			_ = os.Remove(tmpPath)
		}
	}()

	if _, err := tmpFile.Write(data); err != nil {
		_ = tmpFile.Close()
		return fmt.Errorf("write temp file: %w", err)
	}

	// FlushFileBuffers via Windows handle to ensure durability before rename.
	if err := windows.FlushFileBuffers(windows.Handle(tmpFile.Fd())); err != nil {
		_ = tmpFile.Close()
		return fmt.Errorf("FlushFileBuffers: %w", err)
	}
	if err := tmpFile.Close(); err != nil {
		return fmt.Errorf("close temp file: %w", err)
	}

	_ = applyRestrictedFileACL(tmpPath)

	srcPtr, err := windows.UTF16PtrFromString(tmpPath)
	if err != nil {
		return err
	}
	dstPtr, err := windows.UTF16PtrFromString(dstPath)
	if err != nil {
		return err
	}

	r1, _, callErr := procMoveFileEx.Call(
		uintptr(unsafe.Pointer(srcPtr)),
		uintptr(unsafe.Pointer(dstPtr)),
		uintptr(movefileReplaceExisting|movefileWriteThrough),
	)
	if r1 == 0 {
		return fmt.Errorf("MoveFileExW replace %q: %w", dstPath, callErr)
	}
	cleanupTmp = false
	_ = applyRestrictedFileACL(dstPath)
	return nil
}

// applyRestrictedDirACL sets protected DACL: SYSTEM (GA) + Builtin Administrators (GA) + current process user SID (GA).
func applyRestrictedDirACL(path string) error {
	return applySddlACL(path, true)
}

func applyRestrictedFileACL(path string) error {
	return applySddlACL(path, false)
}

func applySddlACL(path string, inherit bool) error {
	userSid, err := currentProcessUserSID()
	if err != nil {
		return err
	}
	flags := ""
	if inherit {
		flags = "OICI;"
	}
	// Grant Generic All only to LocalSystem (SY), Builtin Administrators (BA), and the current service/process user.
	sddl := fmt.Sprintf("D:P(A;%sGA;;;SY)(A;%sGA;;;BA)(A;%sGA;;;%s)", flags, flags, flags, userSid)
	sd, err := windows.SecurityDescriptorFromString(sddl)
	if err != nil {
		return err
	}
	dacl, _, err := sd.DACL()
	if err != nil || dacl == nil {
		return err
	}
	err = windows.SetNamedSecurityInfo(
		path,
		windows.SE_FILE_OBJECT,
		windows.DACL_SECURITY_INFORMATION|windows.PROTECTED_DACL_SECURITY_INFORMATION,
		nil,
		nil,
		dacl,
		nil,
	)
	if err == windows.ERROR_ACCESS_DENIED || err == windows.ERROR_PRIVILEGE_NOT_HELD {
		return nil
	}
	return err
}

func currentProcessUserSID() (string, error) {
	token := windows.GetCurrentProcessToken()
	user, err := token.GetTokenUser()
	if err != nil {
		return "", err
	}
	return user.User.Sid.String(), nil
}
