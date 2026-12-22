package crypto

import (
	"crypto/ed25519"
	"encoding/base64"
	"errors"
	"fmt"
	"sync"
	"time"

	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/persistence"
)

type PendingCommandPayload struct {
	CommandID      string     `json:"commandId"`
	BatchID        string     `json:"batchId"`
	PcID           string     `json:"pcId"`
	AgentID        string     `json:"agentId"`
	Operation      string     `json:"operation"`
	GracePeriodSec int        `json:"gracePeriodSec"`
	ScheduledFor   *time.Time `json:"scheduledFor"`
	IssuedAt       time.Time  `json:"issuedAt"`
	ExpiresAt      time.Time  `json:"expiresAt"`
	Nonce          string     `json:"nonce"`
	KeyID          string     `json:"keyId"`
	Signature      string     `json:"signature"`
	Status         string     `json:"status"`
}

type ExecutionAuthPayload struct {
	CommandID              string    `json:"commandId"`
	PcID                   string    `json:"pcId"`
	AgentID                string    `json:"agentId"`
	Operation              string    `json:"operation"`
	ExecutionAuthNonce     string    `json:"executionAuthNonce"`
	ExecutionAuthExpiresAt time.Time `json:"executionAuthExpiresAt"`
	KeyID                  string    `json:"keyId"`
	ExecutionAuthSignature string    `json:"executionAuthSignature"`
}

// ReplayCache tracks seen command IDs and nonces across agent restarts.
type ReplayCache struct {
	mu          sync.Mutex
	SeenNonces  map[string]time.Time `json:"seenNonces"`
	SeenCmdIDs  map[string]time.Time `json:"seenCommandIds"`
}

func NewReplayCache() *ReplayCache {
	return &ReplayCache{
		SeenNonces: make(map[string]time.Time),
		SeenCmdIDs: make(map[string]time.Time),
	}
}

func (r *ReplayCache) CheckAndRecord(nonce string, commandID string, expiresAt time.Time) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.SeenNonces == nil {
		r.SeenNonces = make(map[string]time.Time)
	}
	if r.SeenCmdIDs == nil {
		r.SeenCmdIDs = make(map[string]time.Time)
	}
	if nonce != "" {
		if _, exists := r.SeenNonces[nonce]; exists {
			return fmt.Errorf("replay detected: nonce %s already consumed", nonce)
		}
		r.SeenNonces[nonce] = expiresAt
	}
	if commandID != "" {
		if _, exists := r.SeenCmdIDs[commandID]; exists {
			return fmt.Errorf("replay detected: command %s already consumed", commandID)
		}
		r.SeenCmdIDs[commandID] = expiresAt
	}
	return nil
}

func (r *ReplayCache) PruneExpired(now time.Time) {
	r.mu.Lock()
	defer r.mu.Unlock()
	for k, exp := range r.SeenNonces {
		if now.After(exp.Add(24 * time.Hour)) {
			delete(r.SeenNonces, k)
		}
	}
	for k, exp := range r.SeenCmdIDs {
		if now.After(exp.Add(24 * time.Hour)) {
			delete(r.SeenCmdIDs, k)
		}
	}
}

func VerifyCommandPayload(
	keys []persistence.TrustedCommandKey,
	cmd PendingCommandPayload,
	expectedAgentID string,
	expectedPcID string,
	serverAdjustedNow time.Time,
	replay *ReplayCache,
) error {
	if cmd.Operation != "SHUTDOWN" && cmd.Operation != "RESTART" {
		return fmt.Errorf("unsupported command operation %q", cmd.Operation)
	}
	if cmd.AgentID != expectedAgentID || cmd.PcID != expectedPcID {
		return errors.New("command identity mismatch (agentId or pcId)")
	}
	if !serverAdjustedNow.Before(cmd.ExpiresAt) {
		return errors.New("command already expired")
	}

	pubKey, err := resolveTrustedEd25519Key(keys, cmd.KeyID)
	if err != nil {
		return err
	}

	var scheduled any
	if cmd.ScheduledFor != nil {
		scheduled = FormatMicrosUTC(*cmd.ScheduledFor)
	}

	canonical, err := CanonicalizeJSON(map[string]any{
		"agentId":        cmd.AgentID,
		"batchId":        cmd.BatchID,
		"commandId":      cmd.CommandID,
		"expiresAt":      FormatMicrosUTC(cmd.ExpiresAt),
		"gracePeriodSec": cmd.GracePeriodSec,
		"issuedAt":       FormatMicrosUTC(cmd.IssuedAt),
		"keyId":          cmd.KeyID,
		"nonce":          cmd.Nonce,
		"operation":      cmd.Operation,
		"pcId":           cmd.PcID,
		"scheduledFor":   scheduled,
	})
	if err != nil {
		return fmt.Errorf("canonicalize command payload: %w", err)
	}

	sigBytes, err := base64.StdEncoding.DecodeString(cmd.Signature)
	if err != nil {
		return fmt.Errorf("decode signature: %w", err)
	}
	if !ed25519.Verify(pubKey, canonical, sigBytes) {
		return errors.New("invalid Ed25519 command signature")
	}

	if replay != nil {
		if err := replay.CheckAndRecord(cmd.Nonce, cmd.CommandID, cmd.ExpiresAt); err != nil {
			return err
		}
	}
	return nil
}

func VerifyExecutionAuth(
	keys []persistence.TrustedCommandKey,
	auth ExecutionAuthPayload,
	expectedAgentID string,
	expectedPcID string,
	expectedCommandID string,
	expectedOperation string,
	serverAdjustedNow time.Time,
	replay *ReplayCache,
) error {
	if auth.CommandID != expectedCommandID || auth.AgentID != expectedAgentID || auth.PcID != expectedPcID {
		return errors.New("execution authorization identity mismatch")
	}
	if auth.Operation != expectedOperation {
		return errors.New("execution authorization operation mismatch")
	}
	if !serverAdjustedNow.Before(auth.ExecutionAuthExpiresAt) {
		return errors.New("execution authorization already expired")
	}

	pubKey, err := resolveTrustedEd25519Key(keys, auth.KeyID)
	if err != nil {
		return err
	}

	canonical, err := CanonicalizeJSON(map[string]any{
		"agentId":                auth.AgentID,
		"commandId":              auth.CommandID,
		"executionAuthExpiresAt": FormatMicrosUTC(auth.ExecutionAuthExpiresAt),
		"executionAuthNonce":     auth.ExecutionAuthNonce,
		"keyId":                  auth.KeyID,
		"operation":              auth.Operation,
		"pcId":                   auth.PcID,
	})
	if err != nil {
		return fmt.Errorf("canonicalize execution auth: %w", err)
	}

	sigBytes, err := base64.StdEncoding.DecodeString(auth.ExecutionAuthSignature)
	if err != nil {
		return fmt.Errorf("decode execution auth signature: %w", err)
	}
	if !ed25519.Verify(pubKey, canonical, sigBytes) {
		return errors.New("invalid Ed25519 execution authorization signature")
	}

	if replay != nil {
		if err := replay.CheckAndRecord(auth.ExecutionAuthNonce, "", auth.ExecutionAuthExpiresAt); err != nil {
			return err
		}
	}
	return nil
}

func resolveTrustedEd25519Key(keys []persistence.TrustedCommandKey, keyID string) (ed25519.PublicKey, error) {
	for _, k := range keys {
		if k.KeyID != keyID {
			continue
		}
		if k.KeyPurpose != "" && k.KeyPurpose != "COMMAND_SIGNING" {
			return nil, fmt.Errorf("key %s has wrong purpose %s", keyID, k.KeyPurpose)
		}
		if k.Status == "REVOKED" {
			return nil, fmt.Errorf("signing key %s is REVOKED", keyID)
		}
		if k.Status != "ACTIVE" && k.Status != "VERIFY_ONLY" {
			return nil, fmt.Errorf("signing key %s has invalid status %s", keyID, k.Status)
		}
		raw, err := base64.StdEncoding.DecodeString(k.PublicKey)
		if err != nil {
			return nil, fmt.Errorf("decode public key %s: %w", keyID, err)
		}
		if len(raw) != ed25519.PublicKeySize {
			return nil, fmt.Errorf("invalid Ed25519 public key length %d for %s", len(raw), keyID)
		}
		return ed25519.PublicKey(raw), nil
	}
	return nil, fmt.Errorf("unknown signing key %s", keyID)
}
