package agent

import (
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"log/slog"
	"os"
	"path/filepath"
	"sync"
	"testing"
	"time"

	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/client"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/commands"
	agentcrypto "github.com/shivam199428/PCWatch/pcwatch-agent/internal/crypto"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/persistence"
)

type mockPowerExecutor struct {
	mu    sync.Mutex
	calls []string
	err   error
}

func (m *mockPowerExecutor) ExecutePower(_ context.Context, operation string, _ int, _ string) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.calls = append(m.calls, operation)
	return m.err
}

func (m *mockPowerExecutor) CallCount() int {
	m.mu.Lock()
	defer m.mu.Unlock()
	return len(m.calls)
}

type mockBackendClient struct {
	mu           sync.Mutex
	acked        []string
	results      []client.CommandResultRequest
	gateErr      error
	authResp     client.AuthorizeExecutionResponse
	authErr      error
	cancelledIDs []string
}

func (b *mockBackendClient) PollPendingCommands(_ context.Context, _, _ string) (client.PollPendingResponse, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	return client.PollPendingResponse{
		ServerTime:          time.Now().UTC(),
		CancelledCommandIDs: b.cancelledIDs,
	}, nil
}

func (b *mockBackendClient) AckCommand(_ context.Context, _, _, commandID string) (client.AckCommandResponse, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.acked = append(b.acked, commandID)
	return client.AckCommandResponse{CommandID: commandID, Status: "ACKNOWLEDGED"}, nil
}

func (b *mockBackendClient) AuthorizeExecution(_ context.Context, _, _, _ string) (client.AuthorizeExecutionResponse, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.authResp, b.authErr
}

func (b *mockBackendClient) ReportCommandResult(_ context.Context, _, _, commandID string, req client.CommandResultRequest) (client.CommandResultResponse, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if req.Status == "EXECUTING" && b.gateErr != nil {
		return client.CommandResultResponse{}, b.gateErr
	}
	b.results = append(b.results, req)
	return client.CommandResultResponse{CommandID: commandID, Status: req.Status}, nil
}

func (b *mockBackendClient) Results() []client.CommandResultRequest {
	b.mu.Lock()
	defer b.mu.Unlock()
	out := make([]client.CommandResultRequest, len(b.results))
	copy(out, b.results)
	return out
}

func signCommandForTest(t *testing.T, priv ed25519.PrivateKey, p agentcrypto.PendingCommandPayload) agentcrypto.PendingCommandPayload {
	t.Helper()
	var scheduled any
	if p.ScheduledFor != nil {
		scheduled = agentcrypto.FormatMicrosUTC(*p.ScheduledFor)
	}
	canonical, err := agentcrypto.CanonicalizeJSON(map[string]any{
		"agentId":        p.AgentID,
		"batchId":        p.BatchID,
		"commandId":      p.CommandID,
		"expiresAt":      agentcrypto.FormatMicrosUTC(p.ExpiresAt),
		"gracePeriodSec": p.GracePeriodSec,
		"issuedAt":       agentcrypto.FormatMicrosUTC(p.IssuedAt),
		"keyId":          p.KeyID,
		"nonce":          p.Nonce,
		"operation":      p.Operation,
		"pcId":           p.PcID,
		"scheduledFor":   scheduled,
	})
	if err != nil {
		t.Fatalf("canonicalize: %v", err)
	}
	p.Signature = base64.StdEncoding.EncodeToString(ed25519.Sign(priv, canonical))
	return p
}

func signAuthForTest(t *testing.T, priv ed25519.PrivateKey, a client.AuthorizeExecutionResponse) client.AuthorizeExecutionResponse {
	t.Helper()
	canonical, err := agentcrypto.CanonicalizeJSON(map[string]any{
		"agentId":                a.AgentID,
		"commandId":              a.CommandID,
		"executionAuthExpiresAt": agentcrypto.FormatMicrosUTC(a.ExecutionAuthExpiresAt),
		"executionAuthNonce":     a.ExecutionAuthNonce,
		"keyId":                  a.KeyID,
		"operation":              a.Operation,
		"pcId":                   a.PcID,
	})
	if err != nil {
		t.Fatalf("canonicalize auth: %v", err)
	}
	a.ExecutionAuthSignature = base64.StdEncoding.EncodeToString(ed25519.Sign(priv, canonical))
	return a
}

func TestPhase12SignatureVerificationAndReplayProtection(t *testing.T) {
	pub, priv, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	keys := []persistence.TrustedCommandKey{
		{
			KeyID:      "cmd-key-01",
			KeyPurpose: "COMMAND_SIGNING",
			PublicKey:  base64.StdEncoding.EncodeToString(pub),
			Status:     "ACTIVE",
		},
	}

	now := time.Now().UTC()
	payload := signCommandForTest(t, priv, agentcrypto.PendingCommandPayload{
		CommandID:      "cmd-1",
		BatchID:        "batch-1",
		PcID:           "pc-1",
		AgentID:        "agent-1",
		Operation:      "SHUTDOWN",
		GracePeriodSec: 0,
		IssuedAt:       now,
		ExpiresAt:      now.Add(10 * time.Minute),
		Nonce:          "nonce-1",
		KeyID:          "cmd-key-01",
		Status:         "PENDING",
	})

	replay := agentcrypto.NewReplayCache()
	if err := agentcrypto.VerifyCommandPayload(keys, payload, "agent-1", "pc-1", now, replay); err != nil {
		t.Fatalf("expected valid signature, got %v", err)
	}
	// Replay must be rejected
	if err := agentcrypto.VerifyCommandPayload(keys, payload, "agent-1", "pc-1", now, replay); err == nil {
		t.Fatal("expected replay detection error")
	}

	// Revoked key must be rejected
	keys[0].Status = "REVOKED"
	payload.CommandID = "cmd-2"
	payload.Nonce = "nonce-2"
	payload = signCommandForTest(t, priv, payload)
	if err := agentcrypto.VerifyCommandPayload(keys, payload, "agent-1", "pc-1", now, replay); err == nil {
		t.Fatal("expected revoked key rejection")
	}

	// Restore ACTIVE key for remaining negative security checks
	keys[0].Status = "ACTIVE"

	// Unknown keyId must be rejected
	unknownKeyCmd := payload
	unknownKeyCmd.CommandID = "cmd-3"
	unknownKeyCmd.Nonce = "nonce-3"
	unknownKeyCmd.KeyID = "unknown-key-99"
	unknownKeyCmd = signCommandForTest(t, priv, unknownKeyCmd)
	if err := agentcrypto.VerifyCommandPayload(keys, unknownKeyCmd, "agent-1", "pc-1", now, replay); err == nil {
		t.Fatal("expected unknown key rejection")
	}

	// Altered signed payload must be rejected
	tampered := payload
	tampered.CommandID = "cmd-4"
	tampered.Nonce = "nonce-4"
	tampered = signCommandForTest(t, priv, tampered)
	tampered.Operation = "RESTART" // tampered after signing
	if err := agentcrypto.VerifyCommandPayload(keys, tampered, "agent-1", "pc-1", now, replay); err == nil {
		t.Fatal("expected tampered payload rejection")
	}

	// Invalid signature bytes must be rejected
	badSig := payload
	badSig.CommandID = "cmd-5"
	badSig.Nonce = "nonce-5"
	badSig.Signature = base64.StdEncoding.EncodeToString(make([]byte, ed25519.SignatureSize))
	if err := agentcrypto.VerifyCommandPayload(keys, badSig, "agent-1", "pc-1", now, replay); err == nil {
		t.Fatal("expected invalid signature rejection")
	}

	// Wrong agent / PC identity must be rejected
	wrongID := signCommandForTest(t, priv, agentcrypto.PendingCommandPayload{
		CommandID: "cmd-6", BatchID: "b1", PcID: "pc-other", AgentID: "agent-other",
		Operation: "SHUTDOWN", GracePeriodSec: 0, IssuedAt: now, ExpiresAt: now.Add(10 * time.Minute),
		Nonce: "nonce-6", KeyID: "cmd-key-01", Status: "PENDING",
	})
	if err := agentcrypto.VerifyCommandPayload(keys, wrongID, "agent-1", "pc-1", now, replay); err == nil {
		t.Fatal("expected wrong agent/pc identity rejection")
	}

	// Expired command must be rejected
	expired := signCommandForTest(t, priv, agentcrypto.PendingCommandPayload{
		CommandID: "cmd-7", BatchID: "b1", PcID: "pc-1", AgentID: "agent-1",
		Operation: "SHUTDOWN", GracePeriodSec: 0, IssuedAt: now.Add(-20 * time.Minute), ExpiresAt: now.Add(-1 * time.Minute),
		Nonce: "nonce-7", KeyID: "cmd-key-01", Status: "PENDING",
	})
	if err := agentcrypto.VerifyCommandPayload(keys, expired, "agent-1", "pc-1", now, replay); err == nil {
		t.Fatal("expected expired command rejection")
	}
}

func TestPhase12ImmediateExecutionAndGateRejectionSafety(t *testing.T) {
	pub, priv, _ := ed25519.GenerateKey(rand.Reader)
	keys := []persistence.TrustedCommandKey{{
		KeyID: "cmd-key-01", KeyPurpose: "COMMAND_SIGNING",
		PublicKey: base64.StdEncoding.EncodeToString(pub), Status: "ACTIVE",
	}}
	now := time.Now().UTC()
	logger := slog.New(slog.NewTextHandler(os.Stdout, nil))

	// 1. Successful immediate execution
	dir1 := t.TempDir()
	exec1 := &mockPowerExecutor{}
	api1 := &mockBackendClient{}
	mgr1, err := commands.NewManager(dir1, exec1, nil, api1, logger)
	if err != nil {
		t.Fatal(err)
	}

	cmd1 := signCommandForTest(t, priv, agentcrypto.PendingCommandPayload{
		CommandID: "cmd-ok", BatchID: "b1", PcID: "pc-1", AgentID: "agent-1",
		Operation: "RESTART", GracePeriodSec: 0, IssuedAt: now, ExpiresAt: now.Add(10 * time.Minute),
		Nonce: "n-ok", KeyID: "cmd-key-01", Status: "PENDING",
	})
	raw1, _ := json.Marshal(cmd1)
	mgr1.ProcessPendingCommands(context.Background(), "https://srv", "tok", "agent-1", "pc-1", keys, now, &now, []json.RawMessage{raw1})

	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) && exec1.CallCount() == 0 {
		time.Sleep(20 * time.Millisecond)
	}
	if exec1.CallCount() != 1 {
		t.Fatalf("expected 1 mock power execution, got %d", exec1.CallCount())
	}
	time.Sleep(50 * time.Millisecond)
	res := api1.Results()
	if len(res) < 2 || res[0].Status != "EXECUTING" || res[1].Status != "SUCCESS" {
		t.Fatalf("unexpected result sequence: %+v", res)
	}

	// 2. Execution gate rejected (409 Cancelled) -> OS executor must NEVER be called
	dir2 := t.TempDir()
	exec2 := &mockPowerExecutor{}
	api2 := &mockBackendClient{gateErr: client.ErrIdempotencyConflict}
	mgr2, err := commands.NewManager(dir2, exec2, nil, api2, logger)
	if err != nil {
		t.Fatal(err)
	}
	cmd2 := signCommandForTest(t, priv, agentcrypto.PendingCommandPayload{
		CommandID: "cmd-cancel", BatchID: "b2", PcID: "pc-1", AgentID: "agent-1",
		Operation: "SHUTDOWN", GracePeriodSec: 0, IssuedAt: now, ExpiresAt: now.Add(10 * time.Minute),
		Nonce: "n-cancel", KeyID: "cmd-key-01", Status: "PENDING",
	})
	raw2, _ := json.Marshal(cmd2)
	mgr2.ProcessPendingCommands(context.Background(), "https://srv", "tok", "agent-1", "pc-1", keys, now, &now, []json.RawMessage{raw2})
	time.Sleep(150 * time.Millisecond)
	if exec2.CallCount() != 0 {
		t.Fatalf("expected 0 power executions when gate rejected, got %d", exec2.CallCount())
	}
}

func TestPhase12CrashRecoveryNeverReinvokesOS(t *testing.T) {
	logger := slog.New(slog.NewTextHandler(os.Stdout, nil))
	dir := t.TempDir()

	preBoot := time.Now().UTC().Add(-1 * time.Hour)
	state := commands.PersistedCommandState{
		ActiveCommand: &commands.ActiveCommandState{
			CommandID:             "cmd-crash",
			Operation:             "SHUTDOWN",
			LocalStage:            commands.StageOSInvocationStarted,
			PreInvocationBootTime: &preBoot,
		},
		ReplayCache: agentcrypto.NewReplayCache(),
	}
	if err := persistence.WriteJSONAtomic(filepath.Join(dir, "command-state.json"), state); err != nil {
		t.Fatal(err)
	}

	exec := &mockPowerExecutor{}
	api := &mockBackendClient{}
	mgr, err := commands.NewManager(dir, exec, nil, api, logger)
	if err != nil {
		t.Fatal(err)
	}

	// Case A: bootTime did NOT advance -> OUTCOME_UNKNOWN, 0 OS calls
	mgr.ReconcileOnStartup(context.Background(), "https://srv", "tok", &preBoot)
	if exec.CallCount() != 0 {
		t.Fatalf("expected 0 OS calls during crash recovery, got %d", exec.CallCount())
	}
	res := api.Results()
	if len(res) != 1 || res[0].Status != "OUTCOME_UNKNOWN" {
		t.Fatalf("expected OUTCOME_UNKNOWN report, got %+v", res)
	}
}
