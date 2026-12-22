package notify

import "context"

// Notifier displays countdown/warning notifications to active interactive user sessions
// without ever blocking command cancellation or execution gates.
type Notifier interface {
	NotifyCountdown(ctx context.Context, commandID string, operation string, gracePeriodSec int, reason string)
}
