package identity

import (
	"errors"
	"time"

	"github.com/google/uuid"
)

type EnrollmentStatus string

const (
	EnrollmentUnenrolled EnrollmentStatus = "UNENROLLED"
)

type LocalIdentity struct {
	InstallationID   string           `json:"installationId"`
	EnrollmentStatus EnrollmentStatus `json:"enrollmentStatus"`
	CreatedAtUTC     time.Time        `json:"createdAtUtc"`
}

func NewLocalIdentity(now time.Time) LocalIdentity {
	return LocalIdentity{
		InstallationID:   uuid.NewString(),
		EnrollmentStatus: EnrollmentUnenrolled,
		CreatedAtUTC:     now.UTC(),
	}
}

func (id LocalIdentity) Validate() error {
	if _, err := uuid.Parse(id.InstallationID); err != nil {
		return errors.New("installationId must be a valid UUID")
	}
	if id.EnrollmentStatus == "" {
		return errors.New("enrollmentStatus must not be empty")
	}
	if id.CreatedAtUTC.IsZero() {
		return errors.New("createdAtUtc must not be zero")
	}
	return nil
}
