package agent

import (
	"context"
	"errors"
	"log/slog"
	"os"
	"path/filepath"
	"sync"
	"time"

	"github.com/google/uuid"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/client"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/collectors"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/commands"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/config"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/executor"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/identity"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/notify"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/persistence"
)

type LocalState struct {
	Identity        identity.LocalIdentity     `json:"identity"`
	LastSnapshot    *collectors.Snapshot       `json:"lastSnapshot,omitempty"`
	Health          collectors.AgentHealthInfo `json:"health"`
	UpdatedAtUTC    time.Time                  `json:"updatedAtUtc"`
}

type Agent struct {
	cfg       config.Config
	collector collectors.Collector
	logger    *slog.Logger
	http      *client.HTTPClient

	mu          sync.Mutex
	state       LocalState
	statePath   string
	creds       *persistence.AgentCredentials
	hbQueue     *client.HeartbeatQueue
	cmdMgr      *commands.Manager
	nextRetryAt time.Time
	paused      bool
}

func New(cfg config.Config, collector collectors.Collector, logger *slog.Logger) (*Agent, error) {
	if err := cfg.Validate(); err != nil {
		return nil, err
	}
	if err := persistence.EnsureSecureDir(cfg.StateDir); err != nil {
		return nil, err
	}

	statePath := filepath.Join(cfg.StateDir, "agent-state.json")
	state, err := loadOrInitState(statePath, cfg.AgentVersion, logger)
	if err != nil {
		return nil, err
	}

	httpClient, err := client.NewHTTPClient(cfg.CACertPath, 15*time.Second)
	if err != nil {
		return nil, err
	}

	hbQueue, err := client.LoadHeartbeatQueue(
		filepath.Join(cfg.StateDir, "pending-heartbeats.json"),
		client.DefaultMaxPendingEntries,
		client.DefaultRetryHorizon,
	)
	if err != nil {
		return nil, err
	}

	var credsPtr *persistence.AgentCredentials
	if loadedCreds, err := persistence.LoadCredentials(cfg.StateDir); err == nil {
		credsPtr = &loadedCreds
	} else if !errors.Is(err, os.ErrNotExist) {
		logger.Warn("failed to load agent credentials; re-enrollment may be required", "error", err.Error())
	}

	cmdMgr, err := commands.NewManager(
		cfg.StateDir,
		executor.NewOSPowerExecutor(),
		notify.NewNotifier(logger),
		httpClient,
		logger,
	)
	if err != nil {
		return nil, err
	}

	return &Agent{
		cfg:       cfg,
		collector: collector,
		logger:    logger,
		http:      httpClient,
		state:     state,
		statePath: statePath,
		creds:     credsPtr,
		hbQueue:   hbQueue,
		cmdMgr:    cmdMgr,
	}, nil
}

func loadOrInitState(path string, agentVersion string, logger *slog.Logger) (LocalState, error) {
	existing, err := persistence.ReadJSONValidated(path, func(s LocalState) error {
		return s.Identity.Validate()
	})
	if err == nil {
		existing.Health.AgentVersion = agentVersion
		existing.Health.LocalStorageHealthy = true
		return existing, nil
	}

	if !errors.Is(err, os.ErrNotExist) {
		logger.Warn("corrupted or invalid local state recovered by reinitializing identity", "error", err.Error())
	}

	now := time.Now().UTC()
	fresh := LocalState{
		Identity: identity.NewLocalIdentity(now),
		Health: collectors.AgentHealthInfo{
			AgentVersion:        agentVersion,
			ServiceState:        "STARTING",
			LocalStorageHealthy: true,
		},
		UpdatedAtUTC: now,
	}
	if err := persistence.WriteJSONAtomic(path, fresh); err != nil {
		return LocalState{}, err
	}
	return fresh, nil
}

func (a *Agent) Run(ctx context.Context) error {
	a.setServiceState("RUNNING")
	a.logger.Info("pcwatch monitoring agent started",
		"installationId", a.state.Identity.InstallationID,
		"version", a.cfg.AgentVersion,
		"intervalSec", int(a.cfg.CollectionInterval.Seconds()))

	// Initial collection and crash reconciliation immediately on startup
	snap, snapErr := a.CollectOnce(ctx)
	a.mu.Lock()
	creds := a.creds
	a.mu.Unlock()
	if creds != nil && a.cmdMgr != nil {
		var bootTime *time.Time
		if snapErr == nil && !snap.Uptime.BootTimeUTC.IsZero() {
			bt := snap.Uptime.BootTimeUTC
			bootTime = &bt
		}
		a.cmdMgr.ReconcileOnStartup(ctx, creds.ServerURL, creds.AgentToken, bootTime)
	}
	a.collectAndSendHeartbeat(ctx)

	ticker := time.NewTicker(a.cfg.CollectionInterval)
	defer ticker.Stop()

	for {
		select {
		case <-ctx.Done():
			a.setServiceState("STOPPED")
			a.logger.Info("pcwatch monitoring agent stopped cleanly")
			return nil
		case <-ticker.C:
			if a.IsPaused() {
				continue
			}
			a.collectAndSendHeartbeat(ctx)
		}
	}
}

func (a *Agent) Enroll(ctx context.Context, serverURL, enrollmentToken string) (client.EnrollResponse, error) {
	snap, err := a.CollectOnce(ctx)
	if err != nil {
		return client.EnrollResponse{}, err
	}

	ipAddr, macAddr := primaryNetworkAddress(snap.Interfaces)
	req := client.EnrollRequest{
		InstallationID: a.state.Identity.InstallationID,
		AgentVersion:   a.cfg.AgentVersion,
		OSFamily:       snap.OS.Family,
		Hostname:       snap.Hostname,
		IPAddress:      ipAddr,
		MACAddress:     macAddr,
		SerialNumber:   snap.Hardware.SerialNumber,
		OSName:         snap.OS.Name,
		OSVersion:      snap.OS.Version,
	}

	resp, err := a.http.Enroll(ctx, serverURL, enrollmentToken, req)
	if err != nil {
		return client.EnrollResponse{}, err
	}

	creds := persistence.AgentCredentials{
		AgentID:            resp.AgentID,
		PcID:               resp.PcID,
		ServerURL:          serverURL,
		AgentToken:         resp.AgentToken,
		EnrollmentStatus:   resp.EnrollmentStatus,
		MinSupportedVer:    resp.MinSupportedVer,
		TrustedCommandKeys: resp.TrustedCommandKeys,
	}
	if err := persistence.SaveCredentials(a.cfg.StateDir, creds); err != nil {
		return client.EnrollResponse{}, err
	}

	a.mu.Lock()
	a.creds = &creds
	a.mu.Unlock()

	a.logger.Info("agent enrolled successfully",
		"agentId", resp.AgentID,
		"pcId", resp.PcID,
		"enrollmentStatus", resp.EnrollmentStatus)

	return resp, nil
}

func (a *Agent) collectAndSendHeartbeat(ctx context.Context) {
	snap, err := a.CollectOnce(ctx)
	if err != nil {
		return
	}

	a.mu.Lock()
	creds := a.creds
	a.mu.Unlock()
	if creds == nil || creds.ServerURL == "" || creds.EnrollmentStatus == "REVOKED" || creds.EnrollmentStatus == "REPLACED" {
		return
	}

	ipAddr, _ := primaryNetworkAddress(snap.Interfaces)
	var ipPtr *string
	if ipAddr != "" {
		ipPtr = &ipAddr
	}
	var bootPtr *time.Time
	if !snap.Uptime.BootTimeUTC.IsZero() {
		bt := snap.Uptime.BootTimeUTC
		bootPtr = &bt
	}
	powerEvents := snap.RecentPower
	if powerEvents == nil {
		powerEvents = []collectors.PowerEventRecord{}
	}

	now := time.Now().UTC()
	hbReq := client.HeartbeatRequest{
		HeartbeatIdempotencyKey: uuid.NewString(),
		AgentTimestamp:          snap.CollectedAtUTC,
		AgentVersion:            a.cfg.AgentVersion,
		IPAddress:               ipPtr,
		BootTime:                bootPtr,
		UptimeSec:               snap.Uptime.UptimeSec,
		CPUPercent:              snap.Metrics.CPUPercent,
		RAMPercent:              snap.Metrics.RAMPercent,
		DiskPercent:             snap.Metrics.DiskPercent,
		ActiveSessionsCount:     snap.Sessions.ActiveCount,
		PowerEvents:             powerEvents,
	}

	a.hbQueue.Enqueue(client.PendingHeartbeat{
		IdempotencyKey: hbReq.HeartbeatIdempotencyKey,
		EnqueuedAtUTC:  now,
		Attempts:       0,
		Payload:        hbReq,
	}, now)
	_ = a.hbQueue.Save()

	a.flushHeartbeatQueue(ctx)
}

func (a *Agent) flushHeartbeatQueue(ctx context.Context) {
	now := time.Now().UTC()
	if now.Before(a.nextRetryAt) {
		return
	}

	for {
		item, ok := a.hbQueue.Peek()
		if !ok {
			return
		}

		a.mu.Lock()
		creds := a.creds
		a.mu.Unlock()
		if creds == nil || creds.EnrollmentStatus == "REVOKED" || creds.EnrollmentStatus == "REPLACED" {
			return
		}

		sendCtx, cancel := context.WithTimeout(ctx, 15*time.Second)
		resp, err := a.http.SendHeartbeat(sendCtx, creds.ServerURL, creds.AgentToken, item.Payload)
		cancel()

		if err == nil {
			a.hbQueue.PopFront()
			_ = a.hbQueue.Save()
			a.nextRetryAt = time.Time{}

			if resp.EnrollmentStatus != "" && resp.EnrollmentStatus != creds.EnrollmentStatus {
				creds.EnrollmentStatus = resp.EnrollmentStatus
				creds.TrustedCommandKeys = resp.TrustedCommandKeys
				_ = persistence.SaveCredentials(a.cfg.StateDir, *creds)
				a.mu.Lock()
				a.creds = creds
				a.mu.Unlock()
			} else if len(resp.TrustedCommandKeys) > 0 {
				creds.TrustedCommandKeys = resp.TrustedCommandKeys
				a.mu.Lock()
				a.creds = creds
				a.mu.Unlock()
			}
			if a.cmdMgr != nil {
				a.cmdMgr.HandleCancelledIDs(resp.CancelledCommandIDs)
				if len(resp.PendingCommands) > 0 && creds.EnrollmentStatus == "ACTIVE" && creds.PcID != "" {
					a.mu.Lock()
					var bootTime *time.Time
					if a.state.LastSnapshot != nil && !a.state.LastSnapshot.Uptime.BootTimeUTC.IsZero() {
						bt := a.state.LastSnapshot.Uptime.BootTimeUTC
						bootTime = &bt
					}
					a.mu.Unlock()
					a.cmdMgr.ProcessPendingCommands(
						ctx, creds.ServerURL, creds.AgentToken, creds.AgentID, creds.PcID,
						resp.TrustedCommandKeys, resp.ServerTime, bootTime, resp.PendingCommands)
				}
			}
			a.logger.Info("heartbeat accepted",
				"agentId", creds.AgentID,
				"enrollmentStatus", resp.EnrollmentStatus,
				"clockSkewSec", resp.ClockSkewSec)
			continue
		}

		if errors.Is(err, client.ErrUnauthorizedOrRevoked) {
			creds.EnrollmentStatus = "REVOKED"
			_ = persistence.SaveCredentials(a.cfg.StateDir, *creds)
			a.mu.Lock()
			a.creds = creds
			a.mu.Unlock()
			a.logger.Error("agent credentials revoked or unauthorized; stopping heartbeats", "error", err.Error())
			return
		}

		if errors.Is(err, client.ErrIdempotencyConflict) {
			a.hbQueue.PopFront()
			_ = a.hbQueue.Save()
			a.logger.Error("heartbeat idempotency conflict; dropped mismatched entry",
				"idempotencyKey", item.IdempotencyKey, "error", err.Error())
			continue
		}

		a.hbQueue.IncrementFrontAttempt()
		_ = a.hbQueue.Save()
		delay := client.BackoffWithJitter(item.Attempts+1, 5*time.Second, 5*time.Minute)
		a.nextRetryAt = time.Now().UTC().Add(delay)
		a.logger.Warn("heartbeat delivery failed; scheduled retry with backoff",
			"idempotencyKey", item.IdempotencyKey,
			"attempt", item.Attempts+1,
			"retryInSec", int(delay.Seconds()),
			"queueLen", a.hbQueue.Len(),
			"error", err.Error())
		return
	}
}

func primaryNetworkAddress(ifaces []collectors.NetworkInterfaceInfo) (string, string) {
	for _, iface := range ifaces {
		if !iface.Up || len(iface.IPv4Addrs) == 0 {
			continue
		}
		return iface.IPv4Addrs[0], iface.MacAddress
	}
	for _, iface := range ifaces {
		if len(iface.IPv4Addrs) > 0 {
			return iface.IPv4Addrs[0], iface.MacAddress
		}
	}
	return "", ""
}

func (a *Agent) CollectOnce(parentCtx context.Context) (collectors.Snapshot, error) {
	ctx, cancel := context.WithTimeout(parentCtx, a.cfg.CollectionTimeout)
	defer cancel()

	start := time.Now()
	snap, err := a.collector.Collect(ctx, a.cfg.MetricsEnabled)
	durationMs := time.Since(start).Milliseconds()

	a.mu.Lock()
	defer a.mu.Unlock()

	now := time.Now().UTC()
	if err != nil {
		a.state.Health.ConsecutiveErrors++
		a.state.Health.LastError = err.Error()
		a.logger.Error("collection cycle failed", "durationMs", durationMs, "error", err.Error())
	} else {
		a.state.Health.ConsecutiveErrors = 0
		a.state.Health.LastError = ""
		a.state.Health.LastCollectionUTC = &now
		a.state.LastSnapshot = &snap
		a.logger.Info("collection cycle completed",
			"durationMs", durationMs,
			"hostname", snap.Hostname,
			"uptimeSec", snap.Uptime.UptimeSec,
			"partialErrors", len(snap.PartialErrors))
	}
	a.state.UpdatedAtUTC = now
	if persistErr := persistence.WriteJSONAtomic(a.statePath, a.state); persistErr != nil {
		a.state.Health.LocalStorageHealthy = false
		a.logger.Error("failed to persist local state", "error", persistErr.Error())
	} else {
		a.state.Health.LocalStorageHealthy = true
	}

	return snap, err
}

func (a *Agent) SetPaused(paused bool) {
	a.mu.Lock()
	a.paused = paused
	if paused {
		a.state.Health.ServiceState = "PAUSED"
	} else {
		a.state.Health.ServiceState = "RUNNING"
	}
	a.mu.Unlock()
}

func (a *Agent) IsPaused() bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	return a.paused
}

func (a *Agent) State() LocalState {
	a.mu.Lock()
	defer a.mu.Unlock()
	return a.state
}

func (a *Agent) setServiceState(state string) {
	a.mu.Lock()
	a.state.Health.ServiceState = state
	a.mu.Unlock()
}
