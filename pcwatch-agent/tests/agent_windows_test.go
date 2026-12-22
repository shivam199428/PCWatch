package agent_test

import (
	"context"
	"errors"
	"log/slog"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"testing"
	"time"

	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/agent"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/collectors"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/config"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/identity"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/logging"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/persistence"
)

type stubCollector struct {
	fn func(ctx context.Context, includeMetrics bool) (collectors.Snapshot, error)
}

func (s stubCollector) Collect(ctx context.Context, includeMetrics bool) (collectors.Snapshot, error) {
	return s.fn(ctx, includeMetrics)
}

func TestConfigValidation(t *testing.T) {
	dir := t.TempDir()
	cfg := config.DefaultConfig(dir)
	if err := cfg.Validate(); err != nil {
		t.Fatalf("expected valid default config, got %v", err)
	}

	badURL := cfg
	badURL.ServerURL = "http://insecure.local"
	if err := badURL.Validate(); err == nil {
		t.Fatal("expected non-HTTPS serverUrl to fail validation")
	}

	badInterval := cfg
	badInterval.CollectionInterval = 1 * time.Second
	if err := badInterval.Validate(); err == nil {
		t.Fatal("expected <5s collectionInterval to fail validation")
	}

	if _, err := config.LoadFromFile(filepath.Join(dir, "missing.json")); err == nil {
		t.Fatal("expected missing config file to fail")
	}

	corruptPath := filepath.Join(dir, "corrupt.json")
	_ = os.WriteFile(corruptPath, []byte("{bad-json"), 0o600)
	if _, err := config.LoadFromFile(corruptPath); err == nil {
		t.Fatal("expected corrupted config file to fail")
	}
}

func TestAtomicPersistenceAndCorruptionRecovery(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "state", "agent-state.json")

	id1 := identity.NewLocalIdentity(time.Now().UTC())
	if err := persistence.WriteJSONAtomic(path, id1); err != nil {
		t.Fatalf("WriteJSONAtomic failed: %v", err)
	}

	loaded, err := persistence.ReadJSONValidated(path, func(id identity.LocalIdentity) error {
		return id.Validate()
	})
	if err != nil {
		t.Fatalf("ReadJSONValidated failed: %v", err)
	}
	if loaded.InstallationID != id1.InstallationID {
		t.Fatalf("expected %s, got %s", id1.InstallationID, loaded.InstallationID)
	}

	// Corrupt the state file and verify Agent recovers safely with a valid new identity
	if err := os.WriteFile(path, []byte("{corrupted"), 0o600); err != nil {
		t.Fatal(err)
	}
	cfg := config.DefaultConfig(dir)
	cfg.StateDir = filepath.Dir(path)
	logger, closer, err := logging.NewLogger(cfg.LogDir, cfg.MaxLogSizeMB, cfg.MaxLogBackups, false)
	if err != nil {
		t.Fatal(err)
	}
	defer closer.Close()

	ag, err := agent.New(cfg, stubCollector{}, logger)
	if err != nil {
		t.Fatalf("expected recovery from corrupted state, got %v", err)
	}
	if err := ag.State().Identity.Validate(); err != nil {
		t.Fatalf("recovered identity invalid: %v", err)
	}
}

func TestDpapiLocalMachineRoundTripAndTamperRejection(t *testing.T) {
	secret := []byte("pcwatch-future-enrollment-secret-test")
	enc, err := persistence.ProtectLocalMachine(secret)
	if err != nil {
		t.Fatalf("ProtectLocalMachine failed: %v", err)
	}
	if string(enc) == string(secret) {
		t.Fatal("DPAPI output must not equal plaintext")
	}

	dec, err := persistence.UnprotectLocalMachine(enc)
	if err != nil {
		t.Fatalf("UnprotectLocalMachine failed: %v", err)
	}
	if string(dec) != string(secret) {
		t.Fatalf("expected %q, got %q", secret, dec)
	}

	enc[len(enc)-1] ^= 0xFF
	if _, err := persistence.UnprotectLocalMachine(enc); err == nil {
		t.Fatal("expected tampered DPAPI ciphertext to fail")
	}
}

func TestAgentLifecycleTimeoutAndErrorTracking(t *testing.T) {
	dir := t.TempDir()
	cfg := config.DefaultConfig(dir)
	cfg.CollectionInterval = 5 * time.Second
	cfg.CollectionTimeout = 1 * time.Second

	logger := slog.New(slog.NewTextHandler(os.Stdout, nil))
	calls := 0
	col := stubCollector{
		fn: func(ctx context.Context, includeMetrics bool) (collectors.Snapshot, error) {
			calls++
			if calls == 1 {
				return collectors.Snapshot{}, errors.New("simulated collector failure")
			}
			<-ctx.Done()
			return collectors.Snapshot{}, ctx.Err()
		},
	}

	ag, err := agent.New(cfg, col, logger)
	if err != nil {
		t.Fatal(err)
	}

	if _, err := ag.CollectOnce(context.Background()); err == nil {
		t.Fatal("expected error on first collect")
	}
	if ag.State().Health.ConsecutiveErrors != 1 {
		t.Fatalf("expected ConsecutiveErrors=1, got %d", ag.State().Health.ConsecutiveErrors)
	}

	// Second call cancels via timeout
	if _, err := ag.CollectOnce(context.Background()); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("expected DeadlineExceeded, got %v", err)
	}
	if ag.State().Health.ConsecutiveErrors != 2 {
		t.Fatalf("expected ConsecutiveErrors=2, got %d", ag.State().Health.ConsecutiveErrors)
	}
}

func TestLogRotationBoundsFileGrowth(t *testing.T) {
	dir := t.TempDir()
	rw, err := logging.NewRotatingFileWriter(filepath.Join(dir, "agent.log"), 1, 2)
	if err != nil {
		t.Fatal(err)
	}
	defer rw.Close()

	chunk := []byte(strings.Repeat("A", 600*1024))
	for i := 0; i < 4; i++ {
		if _, err := rw.Write(chunk); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := os.Stat(filepath.Join(dir, "agent.log.1")); err != nil {
		t.Fatalf("expected rotated backup agent.log.1: %v", err)
	}
}

func TestWindowsCollectorLiveAndResourceFootprint(t *testing.T) {
	dir := t.TempDir()
	cfg := config.DefaultConfig(dir)
	logger := slog.New(slog.NewTextHandler(os.Stdout, nil))

	winCol := collectors.NewWindowsCollector()
	ag, err := agent.New(cfg, winCol, logger)
	if err != nil {
		t.Fatal(err)
	}

	var memBefore runtime.MemStats
	runtime.ReadMemStats(&memBefore)
	goroutinesBefore := runtime.NumGoroutine()

	for i := 0; i < 5; i++ {
		snap, err := ag.CollectOnce(context.Background())
		if err != nil {
			t.Fatalf("live Windows collection %d failed: %v", i, err)
		}
		if snap.Hostname == "" {
			t.Fatal("expected non-empty Windows hostname")
		}
		if snap.OS.Family != "WINDOWS" || snap.OS.Build == "" {
			t.Fatalf("unexpected OS info: %+v", snap.OS)
		}
		if snap.Uptime.UptimeSec <= 0 || snap.Uptime.BootTimeUTC.IsZero() {
			t.Fatalf("unexpected uptime info: %+v", snap.Uptime)
		}
		if snap.Metrics.CPUPercent == nil || snap.Metrics.RAMPercent == nil || snap.Metrics.DiskPercent == nil {
			t.Fatalf("expected CPU/RAM/Disk metrics, got %+v", snap.Metrics)
		}
	}

	runtime.GC()
	var memAfter runtime.MemStats
	runtime.ReadMemStats(&memAfter)
	goroutinesAfter := runtime.NumGoroutine()

	t.Logf("Resource footprint after 5 live Windows collections: HeapAlloc=%.2f MB, Sys=%.2f MB, Goroutines=%d->%d",
		float64(memAfter.HeapAlloc)/(1024*1024),
		float64(memAfter.Sys)/(1024*1024),
		goroutinesBefore,
		goroutinesAfter)

	if goroutinesAfter > goroutinesBefore+2 {
		t.Fatalf("potential goroutine leak: %d -> %d", goroutinesBefore, goroutinesAfter)
	}
}
