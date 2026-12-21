package dbabstractor

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"sync"
	"time"

	"github.com/akto-api-security/guardrails-service/pkg/auth"
)

// LogClient posts guardrails-service logs to database-abstractor.
// It is isolated from Client so log traffic (timeouts, pooling) never affects data fetches.
type LogClient struct {
	baseURL    string
	httpClient *http.Client

	settingsMu    sync.Mutex
	settingsUntil time.Time
	redactLogs    bool
	settingsErr   error
}

// NewLogClient creates a client used only by the async log sink.
func NewLogClient() *LogClient {
	transport := &http.Transport{
		MaxIdleConns:        100,
		MaxIdleConnsPerHost: 10,
		IdleConnTimeout:     90 * time.Second,
	}

	return &LogClient{
		baseURL: buildDatabaseAbstractorURL(),
		httpClient: &http.Client{
			Timeout:   10 * time.Second,
			Transport: transport,
		},
	}
}

// HasServiceToken reports whether database-abstractor auth is configured.
func HasServiceToken() bool {
	return auth.GetDatabaseAbstractorServiceToken() != ""
}

// InsertGuardrailsServiceLog persists a log entry via database-abstractor.
func (c *LogClient) InsertGuardrailsServiceLog(key, message string, timestamp int) error {
	log := map[string]any{
		"key":       key,
		"log":       message,
		"timestamp": timestamp,
	}
	jsonBody, err := json.Marshal(map[string]any{"log": log})
	if err != nil {
		return fmt.Errorf("failed to marshal log body: %w", err)
	}

	resp, err := c.request(http.MethodPost, "/insertGuardrailsServiceLog", bytes.NewReader(jsonBody))
	if err != nil {
		return fmt.Errorf("failed to insert guardrails service log: %w", err)
	}
	defer resp.Body.Close()

	if resp.StatusCode != http.StatusOK {
		respBody, _ := io.ReadAll(resp.Body)
		return fmt.Errorf("insert guardrails service log failed, status: %d, body: %s", resp.StatusCode, string(respBody))
	}
	return nil
}

func (c *LogClient) RedactGuardrailsLogPayloads() (bool, error) {
	c.settingsMu.Lock()
	defer c.settingsMu.Unlock()
	if time.Now().After(c.settingsUntil) {
		c.redactLogs, c.settingsErr = c.fetchLogRedactionSetting()
		c.settingsUntil = time.Now().Add(10 * time.Second)
	}
	return c.redactLogs, c.settingsErr
}

func (c *LogClient) fetchLogRedactionSetting() (bool, error) {
	resp, err := c.request(http.MethodGet, "/fetchAccountSettings", nil)
	if err != nil {
		return false, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return false, fmt.Errorf("fetch account settings failed, status: %d", resp.StatusCode)
	}
	var settings struct {
		AccountSettings struct {
			RedactGuardrailsLogPayloads bool `json:"redactGuardrailsLogPayloads"`
		} `json:"accountSettings"`
	}
	settings.AccountSettings.RedactGuardrailsLogPayloads = true
	if err := json.NewDecoder(resp.Body).Decode(&settings); err != nil {
		return false, err
	}
	return settings.AccountSettings.RedactGuardrailsLogPayloads, nil
}

func (c *LogClient) request(method, path string, body io.Reader) (*http.Response, error) {
	req, err := http.NewRequest(method, c.baseURL+path, body)
	if err != nil {
		return nil, fmt.Errorf("failed to create request: %w", err)
	}
	token := auth.GetDatabaseAbstractorServiceToken()
	if token == "" {
		return nil, fmt.Errorf("DATABASE_ABSTRACTOR_SERVICE_TOKEN not set")
	}
	req.Header.Set("Authorization", token)
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	return c.httpClient.Do(req)
}
