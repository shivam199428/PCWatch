//go:build linux

package notify

import (
	"context"
	"fmt"
	"log/slog"
	"os/exec"
	"strings"
	"time"
)

type LinuxNotifier struct {
	logger *slog.Logger
}

func NewNotifier(logger *slog.Logger) Notifier {
	return &LinuxNotifier{logger: logger}
}

func (n *LinuxNotifier) NotifyCountdown(ctx context.Context, commandID string, operation string, gracePeriodSec int, reason string) {
	msg := fmt.Sprintf("PCWatch: System %s scheduled in %d seconds. Reason: %s (Command %s)",
		operation, gracePeriodSec, reason, commandID)

	go func() {
		nctx, cancel := context.WithTimeout(ctx, 5*time.Second)
		defer cancel()

		// Best-effort wall notification for TTY sessions
		_ = exec.CommandContext(nctx, "wall", msg).Run()

		// Best-effort desktop notification for active graphical sessions via loginctl
		out, err := exec.CommandContext(nctx, "loginctl", "list-sessions", "--no-legend").Output()
		if err != nil {
			if n.logger != nil {
				n.logger.Debug("loginctl list-sessions unavailable", "error", err.Error())
			}
			return
		}
		for _, line := range strings.Split(strings.TrimSpace(string(out)), "\n") {
			fields := strings.Fields(line)
			if len(fields) < 3 {
				continue
			}
			user := fields[2]
			if user == "" || user == "root" || user == "pcwatch" {
				continue
			}
			_ = exec.CommandContext(nctx, "notify-send", "-u", "critical", "PCWatch Power Management", msg).Run()
			break
		}
	}()
}
