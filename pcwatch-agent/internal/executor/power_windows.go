//go:build windows

package executor

import (
	"context"
	"fmt"
	"syscall"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	advapi32                    = windows.NewLazySystemDLL("advapi32.dll")
	procInitiateSystemShutdownEx = advapi32.NewProc("InitiateSystemShutdownExW")
)

const (
	shtdnReasonMajorApplication  uint32 = 0x00040000
	shtdnReasonMinorMaintenance  uint32 = 0x00000001
	shtdnReasonFlagPlanned       uint32 = 0x80000000
)

func (e *OSPowerExecutor) ExecutePower(_ context.Context, operation string, _ int, reason string) error {
	if err := validateOperation(operation); err != nil {
		return err
	}
	if err := enableShutdownPrivilege(); err != nil {
		return fmt.Errorf("%w: enable SeShutdownPrivilege: %v", ErrPreInvocationRejected, err)
	}

	msg := reason
	if msg == "" {
		msg = "PCWatch authorized remote power operation"
	}
	msgPtr, err := syscall.UTF16PtrFromString(msg)
	if err != nil {
		return fmt.Errorf("%w: encode reason: %v", ErrPreInvocationRejected, err)
	}

	var rebootFlag uint32
	if operation == "RESTART" {
		rebootFlag = 1
	}
	// Grace period countdown is managed by the agent prior to the execution gate,
	// so dwTimeout is 0 here.
	r1, _, callErr := procInitiateSystemShutdownEx.Call(
		0,
		uintptr(unsafe.Pointer(msgPtr)),
		0,
		1, // bForceAppsClosed = TRUE
		uintptr(rebootFlag),
		uintptr(shtdnReasonMajorApplication|shtdnReasonMinorMaintenance|shtdnReasonFlagPlanned),
	)
	if r1 == 0 {
		return fmt.Errorf("%w: InitiateSystemShutdownExW: %v", ErrPreInvocationRejected, callErr)
	}
	return nil
}

func enableShutdownPrivilege() error {
	var token windows.Token
	err := windows.OpenProcessToken(
		windows.CurrentProcess(),
		windows.TOKEN_ADJUST_PRIVILEGES|windows.TOKEN_QUERY,
		&token,
	)
	if err != nil {
		return err
	}
	defer token.Close()

	var luid windows.LUID
	privName, err := syscall.UTF16PtrFromString("SeShutdownPrivilege")
	if err != nil {
		return err
	}
	if err := windows.LookupPrivilegeValue(nil, privName, &luid); err != nil {
		return err
	}

	tp := windows.Tokenprivileges{
		PrivilegeCount: 1,
		Privileges: [1]windows.LUIDAndAttributes{
			{
				Luid:       luid,
				Attributes: windows.SE_PRIVILEGE_ENABLED,
			},
		},
	}
	return windows.AdjustTokenPrivileges(token, false, &tp, 0, nil, nil)
}
