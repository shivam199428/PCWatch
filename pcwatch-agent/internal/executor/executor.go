package executor

import (
	"context"
	"errors"
	"fmt"
)

// ErrPreInvocationRejected indicates the OS clearly rejected the shutdown/reboot before initiating it.
var ErrPreInvocationRejected = errors.New("os rejected power operation prior to initiation")

// PowerExecutor executes an allowlisted SHUTDOWN or RESTART operation.
// Tests must inject a mock implementation to avoid shutting down the host.
type PowerExecutor interface {
	ExecutePower(ctx context.Context, operation string, gracePeriodSec int, reason string) error
}

// OSPowerExecutor delegates to the native platform power API.
type OSPowerExecutor struct{}

func NewOSPowerExecutor() *OSPowerExecutor {
	return &OSPowerExecutor{}
}

func validateOperation(op string) error {
	if op != "SHUTDOWN" && op != "RESTART" {
		return fmt.Errorf("%w: unsupported operation %q", ErrPreInvocationRejected, op)
	}
	return nil
}
