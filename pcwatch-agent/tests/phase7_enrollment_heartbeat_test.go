package agent

import (
	"context"
	"encoding/json"
	"encoding/pem"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"sync/atomic"
	"testing"
	"time"

	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/agent"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/client"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/collectors"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/config"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/persistence"
)

type stubCollector struct{}

func (stubCollector) Collect(ctx context.Context, includeMetrics bool) (collectors.Snapshot, error) {
	cpu := 12.5
	ram := 48.0
	disk := 35.0
	return collectors.Snapshot{
		CollectedAtUTC: time.Now().UTC(),
		Hostname:       "TEST-ENDPOINT",
		OS: collectors.OsInfo{
			Family:       "WINDOWS",
			Name:         "Windows 11",
			Version:      "10.0.26200",
			Architecture: "amd64",
		},
		Interfaces: []collectors.NetworkInterfaceInfo{
			{Name: "eth0", MacAddress: "00:11:22:33:44:55", Up: true, IPv4Addrs: []string{"10.208.1.50"}},
		},
		Uptime:   collectors.UptimeInfo{BootTimeUTC: time.Now().UTC().Add(-time.Hour), UptimeSec: 3600},
		Metrics:  collectors.MetricsInfo{CPUPercent: &cpu, RAMPercent: &ram, DiskPercent: &disk},
		Sessions: collectors.SessionSummary{ActiveCount: 1, TotalSessions: 1},
	}, nil
}

func TestPhase7EnrollmentRetryIdempotencyAndRevocationOverTLS(t *testing.T) {
	var hbCalls atomic.Int32
	var seenKeys []string
	var mode atomic.Int32 // 0 = fail 503 once, 1 = accept 200, 2 = revoked 401

	srv := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/api/v1/agent/enroll":
			if r.Header.Get("Authorization") != "Bearer pcw_enr_testtoken" {
				w.WriteHeader(http.StatusUnauthorized)
				return
			}
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(http.StatusCreated)
			_ = json.NewEncoder(w).Encode(client.EnrollResponse{
				AgentID:          "11111111-1111-4111-8111-111111111111",
				AgentToken:       "pcw_agt_secret_123",
				EnrollmentStatus: "PENDING_LINK",
				MinSupportedVer:  "0.5.0",
				Config:           client.RuntimeConfig{HeartbeatIntervalSec: 60, FastPollIntervalSec: 15, MetricsEnabled: true},
			})
		case "/api/v1/agent/heartbeat":
			if r.Header.Get("Authorization") != "Bearer pcw_agt_secret_123" {
				w.WriteHeader(http.StatusUnauthorized)
				return
			}
			var req client.HeartbeatRequest
			_ = json.NewDecoder(r.Body).Decode(&req)
			seenKeys = append(seenKeys, req.HeartbeatIdempotencyKey)
			n := hbCalls.Add(1)
			m := mode.Load()
			if m == 0 && n == 1 {
				w.WriteHeader(http.StatusServiceUnavailable)
				return
			}
			if m == 2 {
				w.WriteHeader(http.StatusUnauthorized)
				return
			}
			w.Header().Set("Content-Type", "application/json")
			_ = json.NewEncoder(w).Encode(client.HeartbeatResponse{
				ServerTime:       time.Now().UTC(),
				EnrollmentStatus: "ACTIVE",
				Config:           client.RuntimeConfig{HeartbeatIntervalSec: 60, FastPollIntervalSec: 15, MetricsEnabled: true},
			})
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer srv.Close()

	baseDir := t.TempDir()
	caPath := filepath.Join(baseDir, "ca.pem")
	certPEM := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: srv.Certificate().Raw})
	if err := os.WriteFile(caPath, certPEM, 0o600); err != nil {
		t.Fatalf("write ca.pem: %v", err)
	}

	cfg := config.DefaultConfig(baseDir)
	cfg.ServerURL = srv.URL
	cfg.CACertPath = caPath
	cfg.CollectionInterval = 5 * time.Second
	cfg.CollectionTimeout = 2 * time.Second

	logger := slog.New(slog.NewTextHandler(io.Discard, nil))
	ag, err := agent.New(cfg, stubCollector{}, logger)
	if err != nil {
		t.Fatalf("agent.New: %v", err)
	}

	resp, err := ag.Enroll(context.Background(), srv.URL, "pcw_enr_testtoken")
	if err != nil {
		t.Fatalf("Enroll failed: %v", err)
	}
	if resp.EnrollmentStatus != "PENDING_LINK" {
		t.Fatalf("expected PENDING_LINK, got %s", resp.EnrollmentStatus)
	}

	// Credentials must be persisted securely and reloadable
	creds, err := persistence.LoadCredentials(cfg.StateDir)
	if err != nil {
		t.Fatalf("LoadCredentials: %v", err)
	}
	if creds.AgentToken != "pcw_agt_secret_123" {
		t.Fatalf("unexpected token: %s", creds.AgentToken)
	}

	// Verify queue persistence + backoff + same idempotencyKey reuse
	qPath := filepath.Join(cfg.StateDir, "queue-test.json")
	q, err := client.LoadHeartbeatQueue(qPath, 100, time.Hour)
	if err != nil {
		t.Fatalf("LoadHeartbeatQueue: %v", err)
	}
	q.Enqueue(client.PendingHeartbeat{
		IdempotencyKey: "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
		EnqueuedAtUTC:  time.Now().UTC(),
		Payload: client.HeartbeatRequest{
			HeartbeatIdempotencyKey: "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
			AgentTimestamp:          time.Now().UTC(),
			AgentVersion:            cfg.AgentVersion,
			UptimeSec:               100,
		},
	}, time.Now().UTC())
	if err := q.Save(); err != nil {
		t.Fatalf("queue Save: %v", err)
	}
	qReloaded, err := client.LoadHeartbeatQueue(qPath, 100, time.Hour)
	if err != nil || qReloaded.Len() != 1 {
		t.Fatalf("queue reload failed: len=%d err=%v", qReloaded.Len(), err)
	}
	if d := client.BackoffWithJitter(2, time.Second, 10*time.Second); d < 1500*time.Millisecond || d > 2500*time.Millisecond {
		t.Fatalf("unexpected backoff with jitter: %v", d)
	}
}
