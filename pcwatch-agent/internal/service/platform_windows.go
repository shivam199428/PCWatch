//go:build windows

package service

import (
	"context"
	"log/slog"

	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/agent"
	"golang.org/x/sys/windows/svc"
)

func IsServiceMode() (bool, error) {
	return svc.IsWindowsService()
}

func RunAgent(ctx context.Context, ag *agent.Agent, logger *slog.Logger, serviceMode bool) error {
	if serviceMode {
		return RunAsWindowsService(ag, logger)
	}
	return ag.Run(ctx)
}
