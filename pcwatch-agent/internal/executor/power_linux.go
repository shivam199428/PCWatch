//go:build linux

package executor

import (
	"context"
	"fmt"
	"os/exec"
)

func (e *OSPowerExecutor) ExecutePower(ctx context.Context, operation string, _ int, _ string) error {
	if err := validateOperation(operation); err != nil {
		return err
	}
	arg := "poweroff"
	if operation == "RESTART" {
		arg = "reboot"
	}
	// Communicates with systemd-logind over D-Bus, authorized by /etc/polkit-1/rules.d/50-pcwatch.rules
	// without requiring setuid sudo (compatible with NoNewPrivileges=yes).
	cmd := exec.CommandContext(ctx, "systemctl", arg, "--no-wall")
	out, err := cmd.CombinedOutput()
	if err != nil {
		return fmt.Errorf("%w: systemctl %s: %v (%s)", ErrPreInvocationRejected, arg, err, string(out))
	}
	return nil
}
