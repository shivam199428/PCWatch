//go:build windows

package service

import (
	"context"
	"fmt"
	"log/slog"
	"time"

	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/agent"
	"golang.org/x/sys/windows/svc"
	"golang.org/x/sys/windows/svc/eventlog"
)

const ServiceName = "PCWatchAgent"

type windowsHandler struct {
	ag     *agent.Agent
	logger *slog.Logger
	elog   *eventlog.Log
}

func RunAsWindowsService(ag *agent.Agent, logger *slog.Logger) error {
	elog, err := eventlog.Open(ServiceName)
	if err != nil {
		elog = nil // Event log source may not be registered during local tests
	} else {
		defer elog.Close()
	}

	h := &windowsHandler{
		ag:     ag,
		logger: logger,
		elog:   elog,
	}
	return svc.Run(ServiceName, h)
}

func (h *windowsHandler) Execute(args []string, r <-chan svc.ChangeRequest, changes chan<- svc.Status) (bool, uint32) {
	const acceptedCmds = svc.AcceptStop | svc.AcceptShutdown | svc.AcceptPauseAndContinue
	changes <- svc.Status{State: svc.StartPending}

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	done := make(chan error, 1)
	go func() {
		done <- h.ag.Run(ctx)
	}()

	changes <- svc.Status{State: svc.Running, Accepts: acceptedCmds}
	h.logInfo("PCWatchAgent service started")

	for {
		select {
		case err := <-done:
			if err != nil {
				h.logError(fmt.Sprintf("PCWatchAgent exited with error: %v", err))
				changes <- svc.Status{State: svc.StopPending}
				return false, 1
			}
			changes <- svc.Status{State: svc.StopPending}
			return false, 0

		case c := <-r:
			switch c.Cmd {
			case svc.Interrogate:
				changes <- c.CurrentStatus
			case svc.Stop, svc.Shutdown:
				h.logInfo("PCWatchAgent stop/shutdown requested")
				changes <- svc.Status{State: svc.StopPending}
				cancel()
				select {
				case <-done:
				case <-time.After(10 * time.Second):
					h.logger.Warn("agent graceful shutdown timed out after 10s")
				}
				return false, 0
			case svc.Pause:
				h.ag.SetPaused(true)
				changes <- svc.Status{State: svc.Paused, Accepts: acceptedCmds}
			case svc.Continue:
				h.ag.SetPaused(false)
				changes <- svc.Status{State: svc.Running, Accepts: acceptedCmds}
			default:
				h.logger.Warn("unexpected service control request", "cmd", c.Cmd)
			}
		}
	}
}

func (h *windowsHandler) logInfo(msg string) {
	h.logger.Info(msg)
	if h.elog != nil {
		_ = h.elog.Info(1, msg)
	}
}

func (h *windowsHandler) logError(msg string) {
	h.logger.Error(msg)
	if h.elog != nil {
		_ = h.elog.Error(1, msg)
	}
}
