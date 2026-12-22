//go:build linux

package agent_test

import (
	"context"
	"log/slog"
	"os"
	"path/filepath"
	"runtime"
	"testing"
	"time"

	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/agent"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/collectors"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/config"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/identity"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/persistence"
)

func TestLinuxCollectorLiveAndAtomicPersistence(t *testing.T) {
	dir := t.TempDir()
	cfg := config.DefaultConfig(dir)
	logger := slog.New(slog.NewTextHandler(os.Stdout, nil))

	col := collectors.NewLinuxCollector()
	ag, err := agent.New(cfg, col, logger)
	if err != nil {
		t.Fatal(err)
	}

	snap, err := ag.CollectOnce(context.Background())
	if err != nil {
		t.Fatalf("live Linux collection failed: %v", err)
	}
	if snap.OS.Family != "LINUX" || snap.Hostname == "" || snap.Uptime.UptimeSec <= 0 {
		t.Fatalf("unexpected live Linux snapshot: %+v", snap)
	}

	statePath := filepath.Join(cfg.StateDir, "agent-state.json")
	info, err := os.Stat(statePath)
	if err != nil {
		t.Fatal(err)
	}
	if info.Mode().Perm() != 0o600 {
		t.Fatalf("expected 0600 state file permissions, got %v", info.Mode().Perm())
	}

	// Corrupted state recovery test
	if err := os.WriteFile(statePath, []byte("{broken"), 0o600); err != nil {
		t.Fatal(err)
	}
	ag2, err := agent.New(cfg, col, logger)
	if err != nil {
		t.Fatalf("expected recovery from corrupted Linux state: %v", err)
	}
	if err := ag2.State().Identity.Validate(); err != nil {
		t.Fatalf("recovered identity invalid: %v", err)
	}

	// Unwritable directory surfaces error safely without corrupting valid state
	roDir := filepath.Join(t.TempDir(), "ro")
	if err := os.MkdirAll(roDir, 0o700); err != nil {
		t.Fatal(err)
	}
	validPath := filepath.Join(roDir, "state.json")
	orig := identity.NewLocalIdentity(time.Now().UTC())
	if err := persistence.WriteJSONAtomic(validPath, orig); err != nil {
		t.Fatal(err)
	}
	_ = os.Chmod(roDir, 0o500)
	defer os.Chmod(roDir, 0o700)
	if os.Geteuid() != 0 {
		next := identity.NewLocalIdentity(time.Now().UTC())
		if err := persistence.WriteJSONAtomic(validPath, next); err == nil {
			t.Fatal("expected WriteJSONAtomic to fail in read-only dir")
		}
		stillValid, err := persistence.ReadJSONValidated(validPath, func(id identity.LocalIdentity) error {
			return id.Validate()
		})
		if err != nil || stillValid.InstallationID != orig.InstallationID {
			t.Fatalf("existing state was altered after failed write: %v", err)
		}
	}

	t.Logf("Linux runtime arch=%s, os=%s", runtime.GOARCH, snap.OS.Name)
}
