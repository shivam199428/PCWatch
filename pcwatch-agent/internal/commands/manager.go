package commands

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"os"
	"path/filepath"
	"sync"
	"time"

	"github.com/google/uuid"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/client"
	agentcrypto "github.com/shivam199428/PCWatch/pcwatch-agent/internal/crypto"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/executor"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/notify"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/persistence"
)

const (
	StageNone                  = ""
	StageAcknowledged          = "ACKNOWLEDGED"
	StageAuthorized            = "AUTHORIZED"
	StageExecutionGateCommit   = "EXECUTION_GATE_COMMITTED"
	StageOSInvocationStarted   = "OS_INVOCATION_STARTED"
	StageOSInvoked             = "OS_INVOKED"
)

type PersistedCommandState struct {
	ActiveCommand               *ActiveCommandState     `json:"activeCommand,omitempty"`
	ReplayCache                 *agentcrypto.ReplayCache `json:"replayCache"`
}

type ActiveCommandState struct {
	CommandID                   string     `json:"commandId"`
	BatchID                     string     `json:"batchId"`
	PcID                        string     `json:"pcId"`
	AgentID                     string     `json:"agentId"`
	Operation                   string     `json:"operation"`
	GracePeriodSec              int        `json:"gracePeriodSec"`
	ScheduledFor                *time.Time `json:"scheduledFor,omitempty"`
	ExpiresAt                   time.Time  `json:"expiresAt"`
	LocalStage                  string     `json:"localStage"`
	ExecutionGateIdempotencyKey string     `json:"executionGateIdempotencyKey,omitempty"`
	ExecutionAuthNonce          string     `json:"executionAuthNonce,omitempty"`
	ExecutionAuthExpiresAt      *time.Time `json:"executionAuthExpiresAt,omitempty"`
	PreInvocationBootTime       *time.Time `json:"preInvocationBootTime,omitempty"`
	InvokedAt                   *time.Time `json:"invokedAt,omitempty"`
}

type BackendClient interface {
	PollPendingCommands(ctx context.Context, serverURL, agentToken string) (client.PollPendingResponse, error)
	AckCommand(ctx context.Context, serverURL, agentToken, commandID string) (client.AckCommandResponse, error)
	AuthorizeExecution(ctx context.Context, serverURL, agentToken, commandID string) (client.AuthorizeExecutionResponse, error)
	ReportCommandResult(ctx context.Context, serverURL, agentToken, commandID string, req client.CommandResultRequest) (client.CommandResultResponse, error)
}

type Manager struct {
	statePath string
	exec      executor.PowerExecutor
	notifier  notify.Notifier
	api       BackendClient
	logger    *slog.Logger

	mu         sync.Mutex
	persisted  PersistedCommandState
	cancelFunc context.CancelFunc
	activeCmd  string
}

func NewManager(stateDir string, exec executor.PowerExecutor, notifier notify.Notifier, api BackendClient, logger *slog.Logger) (*Manager, error) {
	statePath := filepath.Join(stateDir, "command-state.json")
	loaded, err := persistence.ReadJSONValidated(statePath, func(s PersistedCommandState) error {
		return nil
	})
	if err != nil {
		if !errors.Is(err, os.ErrNotExist) && logger != nil {
			logger.Warn("reinitializing corrupted command-state.json", "error", err.Error())
		}
		loaded = PersistedCommandState{
			ReplayCache: agentcrypto.NewReplayCache(),
		}
	}
	if loaded.ReplayCache == nil {
		loaded.ReplayCache = agentcrypto.NewReplayCache()
	}
	return &Manager{
		statePath: statePath,
		exec:      exec,
		notifier:  notifier,
		api:       api,
		logger:    logger,
		persisted: loaded,
	}, nil
}

func (m *Manager) HasActiveCommand() bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.persisted.ActiveCommand != nil
}

// ReconcileOnStartup inspects persisted local command state after an agent/OS restart.
// Once OS_INVOCATION_STARTED has been persisted, it NEVER blindly re-invokes the OS operation.
func (m *Manager) ReconcileOnStartup(ctx context.Context, serverURL, agentToken string, currentBootTime *time.Time) {
	m.mu.Lock()
	active := m.persisted.ActiveCommand
	m.mu.Unlock()
	if active == nil {
		return
	}

	switch active.LocalStage {
	case StageOSInvocationStarted, StageOSInvoked:
		// Practical at-most-once safety: never re-invoke OS shutdown/restart.
		outcome := "OUTCOME_UNKNOWN"
		msg := "Agent restarted after " + active.LocalStage + "; outcome cannot be established without boot confirmation"
		if currentBootTime != nil && active.PreInvocationBootTime != nil && currentBootTime.After(*active.PreInvocationBootTime) {
			outcome = "SUCCESS"
			msg = "Confirmed reboot/shutdown via post-invocation bootTime"
		}
		if m.logger != nil {
			m.logger.Info("reconciling crash/restart command state", "commandId", active.CommandID, "stage", active.LocalStage, "outcome", outcome)
		}
		if serverURL != "" && agentToken != "" {
			_, _ = m.api.ReportCommandResult(ctx, serverURL, agentToken, active.CommandID, client.CommandResultRequest{
				Status:  outcome,
				Message: msg,
			})
		}
		m.clearActiveCommand()

	case StageExecutionGateCommit:
		// Crashed after backend committed EXECUTING but before OS_INVOCATION_STARTED.
		if serverURL != "" && agentToken != "" {
			_, _ = m.api.ReportCommandResult(ctx, serverURL, agentToken, active.CommandID, client.CommandResultRequest{
				Status:  "OUTCOME_UNKNOWN",
				Message: "Agent restarted after execution gate commitment before OS invocation",
			})
		}
		m.clearActiveCommand()

	case StageAuthorized:
		// Scheduled authorization cannot survive expired window across restart.
		if active.ExecutionAuthExpiresAt == nil || !time.Now().UTC().Before(*active.ExecutionAuthExpiresAt) {
			m.clearActiveCommand()
		}
	}
}

func (m *Manager) HandleCancelledIDs(cancelledIDs []string) {
	if len(cancelledIDs) == 0 {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.persisted.ActiveCommand == nil {
		return
	}
	for _, cid := range cancelledIDs {
		if cid == m.persisted.ActiveCommand.CommandID {
			if m.cancelFunc != nil {
				m.cancelFunc()
			}
			// Only clear if we haven't already committed the execution gate
			if m.persisted.ActiveCommand.LocalStage == StageAcknowledged || m.persisted.ActiveCommand.LocalStage == StageAuthorized {
				m.persisted.ActiveCommand = nil
				_ = m.saveLocked()
			}
			return
		}
	}
}

func (m *Manager) ProcessPendingCommands(
	ctx context.Context,
	serverURL string,
	agentToken string,
	agentID string,
	pcID string,
	trustedKeys []persistence.TrustedCommandKey,
	serverAdjustedNow time.Time,
	currentBootTime *time.Time,
	rawCommands []json.RawMessage,
) {
	for _, raw := range rawCommands {
		var cmd agentcrypto.PendingCommandPayload
		if err := json.Unmarshal(raw, &cmd); err != nil {
			if m.logger != nil {
				m.logger.Warn("failed to decode pending command", "error", err.Error())
			}
			continue
		}

		m.mu.Lock()
		alreadyActive := m.persisted.ActiveCommand != nil && m.persisted.ActiveCommand.CommandID == cmd.CommandID
		m.mu.Unlock()
		if alreadyActive {
			continue
		}

		if err := agentcrypto.VerifyCommandPayload(trustedKeys, cmd, agentID, pcID, serverAdjustedNow, m.persisted.ReplayCache); err != nil {
			if m.logger != nil {
				m.logger.Warn("rejected command signature/verification", "commandId", cmd.CommandID, "error", err.Error())
			}
			continue
		}

		if _, err := m.api.AckCommand(ctx, serverURL, agentToken, cmd.CommandID); err != nil {
			if m.logger != nil {
				m.logger.Warn("failed to ack command", "commandId", cmd.CommandID, "error", err.Error())
			}
			continue
		}

		active := &ActiveCommandState{
			CommandID:      cmd.CommandID,
			BatchID:        cmd.BatchID,
			PcID:           cmd.PcID,
			AgentID:        cmd.AgentID,
			Operation:      cmd.Operation,
			GracePeriodSec: cmd.GracePeriodSec,
			ScheduledFor:   cmd.ScheduledFor,
			ExpiresAt:      cmd.ExpiresAt,
			LocalStage:     StageAcknowledged,
		}
		if cmd.ScheduledFor == nil {
			active.ExecutionGateIdempotencyKey = uuid.NewString()
		}

		m.mu.Lock()
		m.persisted.ActiveCommand = active
		if err := m.saveLocked(); err != nil {
			m.mu.Unlock()
			if m.logger != nil {
				m.logger.Error("failed to persist active command state", "error", err.Error())
			}
			continue
		}
		cmdCtx, cancel := context.WithCancel(ctx)
		m.cancelFunc = cancel
		m.activeCmd = cmd.CommandID
		m.mu.Unlock()

		go m.runCommandLifecycle(cmdCtx, serverURL, agentToken, agentID, pcID, trustedKeys, currentBootTime)
	}
}

func (m *Manager) runCommandLifecycle(
	ctx context.Context,
	serverURL string,
	agentToken string,
	agentID string,
	pcID string,
	trustedKeys []persistence.TrustedCommandKey,
	currentBootTime *time.Time,
) {
	defer func() {
		m.mu.Lock()
		m.cancelFunc = nil
		m.activeCmd = ""
		m.mu.Unlock()
	}()

	m.mu.Lock()
	active := m.persisted.ActiveCommand
	m.mu.Unlock()
	if active == nil {
		return
	}

	// Scheduled command path: wait until scheduledFor, then request fresh /authorize-execution
	if active.ScheduledFor != nil {
		waitDur := time.Until(*active.ScheduledFor)
		if waitDur > 0 {
			timer := time.NewTimer(waitDur)
			select {
			case <-ctx.Done():
				timer.Stop()
				return
			case <-timer.C:
			}
		}

		authResp, err := m.api.AuthorizeExecution(ctx, serverURL, agentToken, active.CommandID)
		if err != nil {
			if m.logger != nil {
				m.logger.Warn("scheduled execution authorization rejected", "commandId", active.CommandID, "error", err.Error())
			}
			m.clearActiveCommand()
			return
		}
		authPayload := agentcrypto.ExecutionAuthPayload{
			CommandID:              authResp.CommandID,
			PcID:                   authResp.PcID,
			AgentID:                authResp.AgentID,
			Operation:              authResp.Operation,
			ExecutionAuthNonce:     authResp.ExecutionAuthNonce,
			ExecutionAuthExpiresAt: authResp.ExecutionAuthExpiresAt,
			KeyID:                  authResp.KeyID,
			ExecutionAuthSignature: authResp.ExecutionAuthSignature,
		}
		if err := agentcrypto.VerifyExecutionAuth(trustedKeys, authPayload, agentID, pcID, active.CommandID, active.Operation, time.Now().UTC(), m.persisted.ReplayCache); err != nil {
			if m.logger != nil {
				m.logger.Error("scheduled execution authorization signature verification failed", "commandId", active.CommandID, "error", err.Error())
			}
			m.clearActiveCommand()
			return
		}

		m.mu.Lock()
		if m.persisted.ActiveCommand != nil && m.persisted.ActiveCommand.CommandID == active.CommandID {
			m.persisted.ActiveCommand.LocalStage = StageAuthorized
			m.persisted.ActiveCommand.ExecutionAuthNonce = authResp.ExecutionAuthNonce
			exp := authResp.ExecutionAuthExpiresAt
			m.persisted.ActiveCommand.ExecutionAuthExpiresAt = &exp
			_ = m.saveLocked()
			active = m.persisted.ActiveCommand
		}
		m.mu.Unlock()
	}

	// Grace period countdown (cancellable)
	if active.GracePeriodSec > 0 {
		if m.notifier != nil {
			m.notifier.NotifyCountdown(ctx, active.CommandID, active.Operation, active.GracePeriodSec, "Authorized by PCWatch Administrator")
		}
		if cancelled := m.waitCancellableCountdown(ctx, serverURL, agentToken, active.CommandID, time.Duration(active.GracePeriodSec)*time.Second); cancelled {
			m.clearActiveCommand()
			return
		}
	}

	// Check scheduled execution auth expiry before gate
	if active.ScheduledFor != nil && active.ExecutionAuthExpiresAt != nil && !time.Now().UTC().Before(*active.ExecutionAuthExpiresAt) {
		if m.logger != nil {
			m.logger.Warn("scheduled execution auth expired before execution gate", "commandId", active.CommandID)
		}
		m.clearActiveCommand()
		return
	}

	// Step 1 & 2: Commit atomic execution gate (MUST receive HTTP 200 OK before OS invocation)
	gateReq := client.CommandResultRequest{
		Status:                      "EXECUTING",
		ExecutionGateIdempotencyKey: active.ExecutionGateIdempotencyKey,
		ExecutionAuthNonce:          active.ExecutionAuthNonce,
	}
	if err := m.commitExecutionGateWithRetry(ctx, serverURL, agentToken, active.CommandID, gateReq); err != nil {
		if m.logger != nil {
			m.logger.Warn("execution gate aborted without invoking OS power API", "commandId", active.CommandID, "error", err.Error())
		}
		m.clearActiveCommand()
		return
	}

	// Step 3: Durably persist OS_INVOCATION_STARTED BEFORE calling OS API
	now := time.Now().UTC()
	m.mu.Lock()
	if m.persisted.ActiveCommand != nil {
		m.persisted.ActiveCommand.LocalStage = StageOSInvocationStarted
		m.persisted.ActiveCommand.PreInvocationBootTime = currentBootTime
		m.persisted.ActiveCommand.InvokedAt = &now
		if err := m.saveLocked(); err != nil {
			m.mu.Unlock()
			if m.logger != nil {
				m.logger.Error("failed to persist OS_INVOCATION_STARTED; aborting OS invocation", "error", err.Error())
			}
			_, _ = m.api.ReportCommandResult(ctx, serverURL, agentToken, active.CommandID, client.CommandResultRequest{
				Status:  "FAILED",
				Message: "Failed to persist durable pre-invocation state",
			})
			m.clearActiveCommand()
			return
		}
	}
	m.mu.Unlock()

	// Step 4: Invoke allowlisted OS shutdown/restart API
	execErr := m.exec.ExecutePower(ctx, active.Operation, 0, "PCWatch authorized remote power operation")
	if execErr != nil {
		status := "OUTCOME_UNKNOWN"
		if errors.Is(execErr, executor.ErrPreInvocationRejected) {
			status = "FAILED"
		}
		_, _ = m.api.ReportCommandResult(ctx, serverURL, agentToken, active.CommandID, client.CommandResultRequest{
			Status:  status,
			Message: execErr.Error(),
		})
		m.clearActiveCommand()
		return
	}

	// Step 5: Durably persist OS_INVOKED
	m.mu.Lock()
	if m.persisted.ActiveCommand != nil {
		m.persisted.ActiveCommand.LocalStage = StageOSInvoked
		_ = m.saveLocked()
	}
	m.mu.Unlock()

	// Step 6: Report OS API acceptance when connectivity permits (does not imply shutdown already completed)
	_, _ = m.api.ReportCommandResult(ctx, serverURL, agentToken, active.CommandID, client.CommandResultRequest{
		Status:  "SUCCESS",
		Message: fmt.Sprintf("OS %s API accepted (OS_INVOKED); awaiting OS completion", active.Operation),
	})
	m.clearActiveCommand()
}

func (m *Manager) waitCancellableCountdown(ctx context.Context, serverURL, agentToken, commandID string, total time.Duration) bool {
	deadline := time.Now().Add(total)
	ticker := time.NewTicker(5 * time.Second)
	defer ticker.Stop()

	for {
		rem := time.Until(deadline)
		if rem <= 0 {
			return false
		}
		select {
		case <-ctx.Done():
			return true
		case <-ticker.C:
			if serverURL != "" && agentToken != "" {
				pollResp, err := m.api.PollPendingCommands(ctx, serverURL, agentToken)
				if err == nil {
					for _, cid := range pollResp.CancelledCommandIDs {
						if cid == commandID {
							return true
						}
					}
				}
			}
		}
	}
}

func (m *Manager) commitExecutionGateWithRetry(ctx context.Context, serverURL, agentToken, commandID string, req client.CommandResultRequest) error {
	for attempt := 0; attempt < 3; attempt++ {
		_, err := m.api.ReportCommandResult(ctx, serverURL, agentToken, commandID, req)
		if err == nil {
			m.mu.Lock()
			if m.persisted.ActiveCommand != nil {
				m.persisted.ActiveCommand.LocalStage = StageExecutionGateCommit
				_ = m.saveLocked()
			}
			m.mu.Unlock()
			return nil
		}
		if errors.Is(err, client.ErrIdempotencyConflict) || errors.Is(err, client.ErrUnauthorizedOrRevoked) {
			return err
		}
		var httpErr *client.HTTPStatusError
		if errors.As(err, &httpErr) && (httpErr.StatusCode == http.StatusGone || httpErr.StatusCode == http.StatusConflict || httpErr.StatusCode == http.StatusBadRequest) {
			return err
		}
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(1 * time.Second):
		}
	}
	return errors.New("execution gate confirmation failed after retries")
}

func (m *Manager) clearActiveCommand() {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.persisted.ActiveCommand = nil
	_ = m.saveLocked()
}

func (m *Manager) saveLocked() error {
	m.persisted.ReplayCache.PruneExpired(time.Now().UTC())
	return persistence.WriteJSONAtomic(m.statePath, m.persisted)
}
