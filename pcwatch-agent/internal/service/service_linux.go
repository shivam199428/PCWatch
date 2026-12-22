//go:build linux

package service

import (
	"context"
	"log/slog"
	"net"
	"os"
	"time"

	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/agent"
)

func IsServiceMode() (bool, error) {
	return os.Getenv("NOTIFY_SOCKET") != "" || os.Getenv("INVOCATION_ID") != "", nil
}

func RunAgent(ctx context.Context, ag *agent.Agent, logger *slog.Logger, serviceMode bool) error {
	if serviceMode {
		sdNotify("READY=1")
		defer sdNotify("STOPPING=1")
	}
	err := ag.Run(ctx)
	if err != nil {
		logger.Error("systemd service agent exited with error", "error", err.Error())
	}
	return err
}

func sdNotify(state string) {
	sockPath := os.Getenv("NOTIFY_SOCKET")
	if sockPath == "" {
		return
	}
	conn, err := net.DialTimeout("unixgram", sockPath, 2*time.Second)
	if err != nil {
		return
	}
	defer conn.Close()
	_, _ = conn.Write([]byte(state))
}
