package client

import (
	"errors"
	"math/rand/v2"
	"os"
	"time"

	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/persistence"
)

const (
	DefaultRetryHorizon      = 24 * time.Hour
	DefaultMaxPendingEntries = 1440
)

type PendingHeartbeat struct {
	IdempotencyKey string           `json:"idempotencyKey"`
	EnqueuedAtUTC  time.Time        `json:"enqueuedAtUtc"`
	Attempts       int              `json:"attempts"`
	Payload        HeartbeatRequest `json:"payload"`
}

type HeartbeatQueue struct {
	path       string
	maxEntries int
	horizon    time.Duration
	items      []PendingHeartbeat
}

func LoadHeartbeatQueue(path string, maxEntries int, horizon time.Duration) (*HeartbeatQueue, error) {
	if maxEntries <= 0 {
		maxEntries = DefaultMaxPendingEntries
	}
	if horizon <= 0 {
		horizon = DefaultRetryHorizon
	}
	q := &HeartbeatQueue{
		path:       path,
		maxEntries: maxEntries,
		horizon:    horizon,
	}
	items, err := persistence.ReadJSONValidated(path, func(list []PendingHeartbeat) error {
		return nil
	})
	if err == nil {
		q.items = items
		q.Prune(time.Now().UTC())
	} else if !errors.Is(err, os.ErrNotExist) {
		q.items = nil
	}
	return q, nil
}

func (q *HeartbeatQueue) Enqueue(item PendingHeartbeat, now time.Time) {
	q.Prune(now)
	q.items = append(q.items, item)
	if len(q.items) > q.maxEntries {
		drop := len(q.items) - q.maxEntries
		q.items = append([]PendingHeartbeat(nil), q.items[drop:]...)
	}
}

func (q *HeartbeatQueue) Peek() (PendingHeartbeat, bool) {
	if len(q.items) == 0 {
		return PendingHeartbeat{}, false
	}
	return q.items[0], true
}

func (q *HeartbeatQueue) PopFront() {
	if len(q.items) > 0 {
		q.items = append([]PendingHeartbeat(nil), q.items[1:]...)
	}
}

func (q *HeartbeatQueue) IncrementFrontAttempt() {
	if len(q.items) > 0 {
		q.items[0].Attempts++
	}
}

func (q *HeartbeatQueue) Len() int {
	return len(q.items)
}

func (q *HeartbeatQueue) Prune(now time.Time) int {
	if len(q.items) == 0 {
		return 0
	}
	cutoff := now.Add(-q.horizon)
	kept := q.items[:0]
	pruned := 0
	for _, it := range q.items {
		if it.EnqueuedAtUTC.Before(cutoff) {
			pruned++
			continue
		}
		kept = append(kept, it)
	}
	q.items = kept
	return pruned
}

func (q *HeartbeatQueue) Save() error {
	return persistence.WriteJSONAtomic(q.path, q.items)
}

// BackoffWithJitter returns an exponential backoff duration capped at maxDelay with +/-25% jitter.
func BackoffWithJitter(attempt int, baseDelay, maxDelay time.Duration) time.Duration {
	if attempt < 1 {
		attempt = 1
	}
	if baseDelay <= 0 {
		baseDelay = 5 * time.Second
	}
	if maxDelay < baseDelay {
		maxDelay = 5 * time.Minute
	}
	delay := baseDelay
	for i := 1; i < attempt; i++ {
		if delay >= maxDelay/2 {
			delay = maxDelay
			break
		}
		delay *= 2
	}
	if delay > maxDelay {
		delay = maxDelay
	}
	// +/- 25% jitter
	jitterFactor := 0.75 + rand.Float64()*0.5
	return time.Duration(float64(delay) * jitterFactor)
}
