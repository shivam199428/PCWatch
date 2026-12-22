package integration

import (
	"context"
	"errors"

	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/collectors"
)

var ErrNotImplementedInPhase5 = errors.New("backend integration is deferred to Phase 7")

// EnrollmentClient defines the Phase 7 agent enrollment contract (not implemented in Phase 5).
type EnrollmentClient interface {
	Enroll(ctx context.Context, serverURL string, enrollmentToken string) error
}

// HeartbeatClient defines the Phase 7 telemetry heartbeat contract (not implemented in Phase 5).
type HeartbeatClient interface {
	SendHeartbeat(ctx context.Context, snapshot collectors.Snapshot) error
}
