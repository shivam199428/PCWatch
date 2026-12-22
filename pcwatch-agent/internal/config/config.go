package config

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"time"
)

const (
	DefaultAgentVersion       = "0.5.0-phase5"
	DefaultCollectionInterval = 60 * time.Second
	DefaultCollectionTimeout  = 10 * time.Second
	DefaultMaxLogSizeMB       = 10
	DefaultMaxLogBackups      = 5
)

type Config struct {
	AgentVersion       string        `json:"agentVersion"`
	StateDir           string        `json:"stateDir"`
	LogDir             string        `json:"logDir"`
	ServerURL          string        `json:"serverUrl,omitempty"`
	CACertPath         string        `json:"caCertPath,omitempty"`
	CollectionInterval time.Duration `json:"collectionIntervalNs"`
	CollectionTimeout  time.Duration `json:"collectionTimeoutNs"`
	MetricsEnabled     bool          `json:"metricsEnabled"`
	MaxLogSizeMB       int           `json:"maxLogSizeMb"`
	MaxLogBackups      int           `json:"maxLogBackups"`
}

func DefaultConfig(baseDir string) Config {
	if baseDir == "" {
		baseDir = DefaultBaseDir
	}
	return Config{
		AgentVersion:       DefaultAgentVersion,
		StateDir:           filepath.Join(baseDir, "state"),
		LogDir:             filepath.Join(baseDir, "logs"),
		CollectionInterval: DefaultCollectionInterval,
		CollectionTimeout:  DefaultCollectionTimeout,
		MetricsEnabled:     true,
		MaxLogSizeMB:       DefaultMaxLogSizeMB,
		MaxLogBackups:      DefaultMaxLogBackups,
	}
}

func LoadFromFile(path string) (Config, error) {
	data, err := os.ReadFile(path)
	if err != nil {
		return Config{}, fmt.Errorf("read config %q: %w", path, err)
	}
	var cfg Config
	if err := json.Unmarshal(data, &cfg); err != nil {
		return Config{}, fmt.Errorf("parse config %q: %w", path, err)
	}
	if err := cfg.Validate(); err != nil {
		return Config{}, fmt.Errorf("invalid config %q: %w", path, err)
	}
	return cfg, nil
}

func SaveToFile(path string, cfg Config) error {
	if err := cfg.Validate(); err != nil {
		return fmt.Errorf("invalid config: %w", err)
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return fmt.Errorf("create config dir: %w", err)
	}
	data, err := json.MarshalIndent(cfg, "", "  ")
	if err != nil {
		return fmt.Errorf("marshal config: %w", err)
	}
	return os.WriteFile(path, data, 0o600)
}

func (c Config) Validate() error {
	if c.AgentVersion == "" {
		return errors.New("agentVersion must not be empty")
	}
	if c.StateDir == "" {
		return errors.New("stateDir must not be empty")
	}
	if c.LogDir == "" {
		return errors.New("logDir must not be empty")
	}
	if c.CollectionInterval < 5*time.Second || c.CollectionInterval > 24*time.Hour {
		return errors.New("collectionInterval must be between 5s and 24h")
	}
	if c.CollectionTimeout < 1*time.Second || c.CollectionTimeout >= c.CollectionInterval {
		return errors.New("collectionTimeout must be >= 1s and < collectionInterval")
	}
	if c.MaxLogSizeMB < 1 || c.MaxLogSizeMB > 500 {
		return errors.New("maxLogSizeMb must be between 1 and 500")
	}
	if c.MaxLogBackups < 1 || c.MaxLogBackups > 50 {
		return errors.New("maxLogBackups must be between 1 and 50")
	}
	if c.ServerURL != "" {
		u, err := url.Parse(c.ServerURL)
		if err != nil || u.Scheme != "https" || u.Host == "" {
			return errors.New("serverUrl must be a valid https:// URL when specified")
		}
	}
	return nil
}
