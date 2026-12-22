package client

import (
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"strings"
	"time"

	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/collectors"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/persistence"
)

var (
	ErrUnauthorizedOrRevoked = errors.New("agent credential rejected or revoked")
	ErrIdempotencyConflict   = errors.New("heartbeat idempotency key conflict")
	ErrVersionUnsupported    = errors.New("agent version below minimum supported version")
)

type HTTPStatusError struct {
	StatusCode int
	Detail     string
}

func (e *HTTPStatusError) Error() string {
	if e.Detail != "" {
		return fmt.Sprintf("HTTP %d: %s", e.StatusCode, e.Detail)
	}
	return fmt.Sprintf("HTTP %d", e.StatusCode)
}

type EnrollRequest struct {
	InstallationID string `json:"installationId"`
	AgentVersion   string `json:"agentVersion"`
	OSFamily       string `json:"osFamily"`
	Hostname       string `json:"hostname,omitempty"`
	IPAddress      string `json:"ipAddress,omitempty"`
	MACAddress     string `json:"macAddress,omitempty"`
	SerialNumber   string `json:"serialNumber,omitempty"`
	OSName         string `json:"osName,omitempty"`
	OSVersion      string `json:"osVersion,omitempty"`
	ServiceAccount string `json:"serviceAccount,omitempty"`
}

type RuntimeConfig struct {
	HeartbeatIntervalSec int  `json:"heartbeatIntervalSec"`
	FastPollIntervalSec  int  `json:"fastPollIntervalSec"`
	MetricsEnabled       bool `json:"metricsEnabled"`
}

type EnrollResponse struct {
	PcID               string                          `json:"pcId,omitempty"`
	AgentID            string                          `json:"agentId"`
	AgentToken         string                          `json:"agentToken"`
	EnrollmentStatus   string                          `json:"enrollmentStatus"`
	MinSupportedVer    string                          `json:"minSupportedVersion"`
	TrustedCommandKeys []persistence.TrustedCommandKey `json:"trustedCommandKeys"`
	Config             RuntimeConfig                   `json:"config"`
}

type EnrollmentStatusResponse struct {
	AgentID          string        `json:"agentId"`
	PcID             string        `json:"pcId,omitempty"`
	EnrollmentStatus string        `json:"enrollmentStatus"`
	MinSupportedVer  string        `json:"minSupportedVersion"`
	Config           RuntimeConfig `json:"config"`
}

type HeartbeatRequest struct {
	HeartbeatIdempotencyKey string                        `json:"heartbeatIdempotencyKey"`
	AgentTimestamp          time.Time                     `json:"agentTimestamp"`
	AgentVersion            string                        `json:"agentVersion"`
	IPAddress               *string                       `json:"ipAddress"`
	BootTime                *time.Time                    `json:"bootTime"`
	UptimeSec               int64                         `json:"uptimeSec"`
	CPUPercent              *float64                      `json:"cpuPercent"`
	RAMPercent              *float64                      `json:"ramPercent"`
	DiskPercent             *float64                      `json:"diskPercent"`
	ActiveSessionsCount     int                           `json:"activeSessionsCount"`
	PowerEvents             []collectors.PowerEventRecord `json:"powerEvents"`
}

type HeartbeatResponse struct {
	ServerTime          time.Time                       `json:"serverTime"`
	EnrollmentStatus    string                          `json:"enrollmentStatus"`
	ClockSkewSec        int64                           `json:"clockSkewSec"`
	ClockSkewWarning    bool                            `json:"clockSkewWarning"`
	TrustedCommandKeys  []persistence.TrustedCommandKey `json:"trustedCommandKeys"`
	Config              RuntimeConfig                   `json:"config"`
	PendingCommands     []json.RawMessage               `json:"pendingCommands"`
	CancelledCommandIDs []string                        `json:"cancelledCommandIds"`
}

type RotateTokenResponse struct {
	AgentID        string    `json:"agentId"`
	AgentToken     string    `json:"agentToken"`
	TokenExpiresAt time.Time `json:"tokenExpiresAt"`
}

type HTTPClient struct {
	http *http.Client
}

func NewHTTPClient(caCertPath string, timeout time.Duration) (*HTTPClient, error) {
	if timeout <= 0 {
		timeout = 15 * time.Second
	}
	tlsCfg := &tls.Config{
		MinVersion: tls.VersionTLS12,
	}
	if strings.TrimSpace(caCertPath) != "" {
		pemBytes, err := os.ReadFile(caCertPath)
		if err != nil {
			return nil, fmt.Errorf("read caCertPath %q: %w", caCertPath, err)
		}
		pool, err := x509.SystemCertPool()
		if err != nil || pool == nil {
			pool = x509.NewCertPool()
		}
		if !pool.AppendCertsFromPEM(pemBytes) {
			return nil, fmt.Errorf("no valid PEM certificates found in %q", caCertPath)
		}
		tlsCfg.RootCAs = pool
	}
	tr := &http.Transport{
		TLSClientConfig:     tlsCfg,
		MaxIdleConns:        10,
		IdleConnTimeout:     90 * time.Second,
		TLSHandshakeTimeout: 10 * time.Second,
	}
	return &HTTPClient{
		http: &http.Client{
			Timeout:   timeout,
			Transport: tr,
		},
	}, nil
}

func (c *HTTPClient) Enroll(ctx context.Context, serverURL, enrollmentToken string, req EnrollRequest) (EnrollResponse, error) {
	var out EnrollResponse
	err := c.doJSON(ctx, http.MethodPost, strings.TrimRight(serverURL, "/")+"/api/v1/agent/enroll", enrollmentToken, req, &out)
	return out, err
}

func (c *HTTPClient) GetEnrollmentStatus(ctx context.Context, serverURL, agentToken string) (EnrollmentStatusResponse, error) {
	var out EnrollmentStatusResponse
	err := c.doJSON(ctx, http.MethodGet, strings.TrimRight(serverURL, "/")+"/api/v1/agent/enroll/status", agentToken, nil, &out)
	return out, err
}

func (c *HTTPClient) SendHeartbeat(ctx context.Context, serverURL, agentToken string, req HeartbeatRequest) (HeartbeatResponse, error) {
	var out HeartbeatResponse
	err := c.doJSON(ctx, http.MethodPost, strings.TrimRight(serverURL, "/")+"/api/v1/agent/heartbeat", agentToken, req, &out)
	return out, err
}

func (c *HTTPClient) RotateToken(ctx context.Context, serverURL, agentToken string) (RotateTokenResponse, error) {
	var out RotateTokenResponse
	err := c.doJSON(ctx, http.MethodPost, strings.TrimRight(serverURL, "/")+"/api/v1/agent/rotate-token", agentToken, nil, &out)
	return out, err
}

func (c *HTTPClient) doJSON(ctx context.Context, method, fullURL, bearerToken string, body any, out any) error {
	var bodyReader io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			return fmt.Errorf("marshal request: %w", err)
		}
		bodyReader = bytes.NewReader(raw)
	}
	req, err := http.NewRequestWithContext(ctx, method, fullURL, bodyReader)
	if err != nil {
		return fmt.Errorf("build request: %w", err)
	}
	req.Header.Set("Accept", "application/json")
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if bearerToken != "" {
		req.Header.Set("Authorization", "Bearer "+bearerToken)
	}

	resp, err := c.http.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()

	respBytes, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if err != nil {
		return fmt.Errorf("read response: %w", err)
	}

	if resp.StatusCode >= 200 && resp.StatusCode < 300 {
		if out != nil && len(respBytes) > 0 {
			if err := json.Unmarshal(respBytes, out); err != nil {
				return fmt.Errorf("decode response: %w", err)
			}
		}
		return nil
	}

	detail := extractProblemDetail(respBytes)
	switch resp.StatusCode {
	case http.StatusUnauthorized, http.StatusForbidden:
		return fmt.Errorf("%w: %s", ErrUnauthorizedOrRevoked, detail)
	case http.StatusConflict:
		return fmt.Errorf("%w: %s", ErrIdempotencyConflict, detail)
	case http.StatusUpgradeRequired:
		return fmt.Errorf("%w: %s", ErrVersionUnsupported, detail)
	default:
		return &HTTPStatusError{StatusCode: resp.StatusCode, Detail: detail}
	}
}

func extractProblemDetail(raw []byte) string {
	var pd struct {
		Detail string `json:"detail"`
		Title  string `json:"title"`
	}
	if err := json.Unmarshal(raw, &pd); err == nil {
		if pd.Detail != "" {
			return pd.Detail
		}
		if pd.Title != "" {
			return pd.Title
		}
	}
	return strings.TrimSpace(string(raw))
}

type PollPendingResponse struct {
	ServerTime          time.Time         `json:"serverTime"`
	PendingCommands     []json.RawMessage `json:"pendingCommands"`
	CancelledCommandIDs []string          `json:"cancelledCommandIds"`
}

type AckCommandResponse struct {
	CommandID string `json:"commandId"`
	Status    string `json:"status"`
}

type AuthorizeExecutionResponse struct {
	CommandID              string    `json:"commandId"`
	PcID                   string    `json:"pcId"`
	AgentID                string    `json:"agentId"`
	Operation              string    `json:"operation"`
	ExecutionAuthNonce     string    `json:"executionAuthNonce"`
	ExecutionAuthExpiresAt time.Time `json:"executionAuthExpiresAt"`
	KeyID                  string    `json:"keyId"`
	ExecutionAuthSignature string    `json:"executionAuthSignature"`
}

type CommandResultRequest struct {
	Status                      string `json:"status"`
	ExecutionGateIdempotencyKey string `json:"executionGateIdempotencyKey,omitempty"`
	ExecutionAuthNonce          string `json:"executionAuthNonce,omitempty"`
	Message                     string `json:"message,omitempty"`
}

type CommandResultResponse struct {
	CommandID        string `json:"commandId"`
	Status           string `json:"status"`
	IdempotentReplay bool   `json:"idempotentReplay"`
}

func (c *HTTPClient) PollPendingCommands(ctx context.Context, serverURL, agentToken string) (PollPendingResponse, error) {
	var out PollPendingResponse
	err := c.doJSON(ctx, http.MethodGet, strings.TrimRight(serverURL, "/")+"/api/v1/agent/commands/pending", agentToken, nil, &out)
	return out, err
}

func (c *HTTPClient) AckCommand(ctx context.Context, serverURL, agentToken, commandID string) (AckCommandResponse, error) {
	var out AckCommandResponse
	err := c.doJSON(ctx, http.MethodPost, strings.TrimRight(serverURL, "/")+"/api/v1/agent/commands/"+commandID+"/ack", agentToken, map[string]any{}, &out)
	return out, err
}

func (c *HTTPClient) AuthorizeExecution(ctx context.Context, serverURL, agentToken, commandID string) (AuthorizeExecutionResponse, error) {
	var out AuthorizeExecutionResponse
	err := c.doJSON(ctx, http.MethodPost, strings.TrimRight(serverURL, "/")+"/api/v1/agent/commands/"+commandID+"/authorize-execution", agentToken, map[string]any{}, &out)
	return out, err
}

func (c *HTTPClient) ReportCommandResult(ctx context.Context, serverURL, agentToken, commandID string, req CommandResultRequest) (CommandResultResponse, error) {
	var out CommandResultResponse
	err := c.doJSON(ctx, http.MethodPost, strings.TrimRight(serverURL, "/")+"/api/v1/agent/commands/"+commandID+"/result", agentToken, req, &out)
	return out, err
}
