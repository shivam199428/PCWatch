package collectors

import (
	"context"
	"time"
)

type OsInfo struct {
	Family       string `json:"family"`
	Name         string `json:"name"`
	Edition      string `json:"edition,omitempty"`
	Version      string `json:"version"`
	Build        string `json:"build,omitempty"`
	Architecture string `json:"architecture"`
}

type HardwareInfo struct {
	Manufacturer string `json:"manufacturer,omitempty"`
	Model        string `json:"model,omitempty"`
	SerialNumber string `json:"serialNumber,omitempty"`
	BiosVendor   string `json:"biosVendor,omitempty"`
	BiosVersion  string `json:"biosVersion,omitempty"`
}

type NetworkInterfaceInfo struct {
	Name        string   `json:"name"`
	MacAddress  string   `json:"macAddress,omitempty"`
	Up          bool     `json:"up"`
	IPv4Addrs   []string `json:"ipv4Addrs,omitempty"`
	IPv6Addrs   []string `json:"ipv6Addrs,omitempty"`
}

type UptimeInfo struct {
	BootTimeUTC time.Time `json:"bootTimeUtc"`
	UptimeSec   int64     `json:"uptimeSec"`
}

type MetricsInfo struct {
	CPUPercent  *float64 `json:"cpuPercent,omitempty"`
	RAMPercent  *float64 `json:"ramPercent,omitempty"`
	DiskPercent *float64 `json:"diskPercent,omitempty"`
}

type SessionSummary struct {
	ActiveCount       int `json:"activeCount"`
	DisconnectedCount int `json:"disconnectedCount"`
	TotalSessions     int `json:"totalSessions"`
}

type PowerEventRecord struct {
	EventType  string    `json:"eventType"`
	Confidence string    `json:"confidence"`
	EventID    uint32    `json:"eventId"`
	OccurredAt time.Time `json:"occurredAtUtc"`
}

type AgentHealthInfo struct {
	AgentVersion       string     `json:"agentVersion"`
	ServiceState       string     `json:"serviceState"`
	LastCollectionUTC  *time.Time `json:"lastCollectionUtc,omitempty"`
	ConsecutiveErrors  int        `json:"consecutiveErrors"`
	LastError          string     `json:"lastError,omitempty"`
	LocalStorageHealthy bool      `json:"localStorageHealthy"`
}

type Snapshot struct {
	CollectedAtUTC time.Time              `json:"collectedAtUtc"`
	Hostname       string                 `json:"hostname"`
	OS             OsInfo                 `json:"os"`
	Hardware       HardwareInfo           `json:"hardware"`
	Interfaces     []NetworkInterfaceInfo `json:"interfaces"`
	Uptime         UptimeInfo             `json:"uptime"`
	Metrics        MetricsInfo            `json:"metrics"`
	Sessions       SessionSummary         `json:"sessions"`
	RecentPower    []PowerEventRecord     `json:"recentPowerEvents,omitempty"`
	PartialErrors  []string               `json:"partialErrors,omitempty"`
}

type Collector interface {
	Collect(ctx context.Context, includeMetrics bool) (Snapshot, error)
}
