package persistence

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"time"
)

const credentialsFileName = "credentials.dat"

type TrustedCommandKey struct {
	KeyID      string `json:"keyId"`
	KeyPurpose string `json:"keyPurpose"`
	PublicKey  string `json:"publicKey"`
	Status     string `json:"status"`
}

type AgentCredentials struct {
	AgentID            string              `json:"agentId"`
	PcID               string              `json:"pcId,omitempty"`
	ServerURL          string              `json:"serverUrl"`
	AgentToken         string              `json:"agentToken"`
	EnrollmentStatus   string              `json:"enrollmentStatus"`
	MinSupportedVer    string              `json:"minSupportedVersion,omitempty"`
	TrustedCommandKeys []TrustedCommandKey `json:"trustedCommandKeys,omitempty"`
	UpdatedAtUTC       time.Time           `json:"updatedAtUtc"`
}

func SaveCredentials(stateDir string, creds AgentCredentials) error {
	if err := EnsureSecureDir(stateDir); err != nil {
		return err
	}
	creds.UpdatedAtUTC = time.Now().UTC()
	raw, err := json.Marshal(creds)
	if err != nil {
		return fmt.Errorf("marshal credentials: %w", err)
	}
	protected, err := ProtectCredential(raw)
	if err != nil {
		return fmt.Errorf("protect credentials: %w", err)
	}
	return writeBytesAtomic(filepath.Join(stateDir, credentialsFileName), protected)
}

func LoadCredentials(stateDir string) (AgentCredentials, error) {
	path := filepath.Join(stateDir, credentialsFileName)
	blob, err := os.ReadFile(path)
	if err != nil {
		return AgentCredentials{}, err
	}
	if len(blob) == 0 {
		return AgentCredentials{}, errors.New("credentials file is empty")
	}
	raw, err := UnprotectCredential(blob)
	if err != nil {
		return AgentCredentials{}, fmt.Errorf("unprotect credentials: %w", err)
	}
	var creds AgentCredentials
	if err := json.Unmarshal(raw, &creds); err != nil {
		return AgentCredentials{}, fmt.Errorf("parse credentials: %w", err)
	}
	if creds.AgentID == "" || creds.AgentToken == "" {
		return AgentCredentials{}, errors.New("incomplete credentials")
	}
	return creds, nil
}
