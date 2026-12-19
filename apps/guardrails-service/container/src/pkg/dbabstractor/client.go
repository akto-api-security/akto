package dbabstractor

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"strings"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp/localization"
	"github.com/akto-api-security/guardrails-service/pkg/auth"
	"go.uber.org/zap"
)

// Client represents a client for database-abstractor service
type Client struct {
	baseURL    string
	httpClient *http.Client
	logger     *zap.Logger
}

// NewClient creates a new database-abstractor client
func NewClient(logger *zap.Logger) *Client {
	baseURL := buildDatabaseAbstractorURL()

	transport := &http.Transport{
		MaxIdleConns:        100,
		MaxIdleConnsPerHost: 50,
		MaxConnsPerHost:     100,
		IdleConnTimeout:     90 * time.Second,
		ForceAttemptHTTP2:   true,
	}

	return &Client{
		baseURL: baseURL,
		httpClient: &http.Client{
			Timeout:   30 * time.Second,
			Transport: transport,
		},
		logger: logger,
	}
}

// buildDatabaseAbstractorURL builds the database abstractor URL
// Similar to buildDbAbstractorUrl() in ClientActor.java
func buildDatabaseAbstractorURL() string {
	dbAbsHost := os.Getenv("DATABASE_ABSTRACTOR_SERVICE_URL")
	if dbAbsHost == "" {
		dbAbsHost = "https://cyborg.akto.io"
	}

	dbAbsHost = strings.TrimSuffix(dbAbsHost, "/")

	return dbAbsHost + "/api"
}

// FetchGuardrailPolicies fetches guardrail policies from database-abstractor service
func (c *Client) FetchGuardrailPolicies() ([]byte, error) {
	url := c.baseURL + "/fetchGuardrailPolicies"

	// Create POST request with empty body
	req, err := http.NewRequest("POST", url, bytes.NewBuffer([]byte("{}")))
	if err != nil {
		return nil, fmt.Errorf("failed to create request: %w", err)
	}

	// Add JWT token to Authorization header
	token := auth.GetDatabaseAbstractorServiceToken()
	if token == "" {
		return nil, fmt.Errorf("DATABASE_ABSTRACTOR_SERVICE_TOKEN not set")
	}
	req.Header.Set("Authorization", token)
	req.Header.Set("Content-Type", "application/json")

	c.logger.Info("Fetching guardrail policies", zap.String("url", url))

	resp, err := c.httpClient.Do(req)
	if err != nil {
		return nil, fmt.Errorf("failed to fetch guardrail policies: %w", err)
	}
	defer resp.Body.Close()

	body, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, fmt.Errorf("failed to read response body: %w", err)
	}

	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("failed to fetch guardrail policies, status: %d, body: %s", resp.StatusCode, string(body))
	}

	c.logger.Info("Successfully fetched guardrail policies",
		zap.Int("responseSize", len(body)),
		zap.String("responsePreview", string(body[:min(len(body), 500)])))

	return body, nil
}

// FetchMcpAuditInfo fetches MCP audit policies from database-abstractor service
func (c *Client) FetchMcpAuditInfo() ([]byte, error) {
	url := c.baseURL + "/fetchMcpAuditInfo"

	// Create request body with remarksList
	requestBody := map[string]any{
		"remarksList": []string{"Conditionally Approved", "Rejected", "Approved"},
	}
	jsonBody, err := json.Marshal(requestBody)
	if err != nil {
		return nil, fmt.Errorf("failed to marshal request body: %w", err)
	}

	// Create POST request
	req, err := http.NewRequest("POST", url, bytes.NewBuffer(jsonBody))
	if err != nil {
		return nil, fmt.Errorf("failed to create request: %w", err)
	}

	// Add JWT token to Authorization header
	token := auth.GetDatabaseAbstractorServiceToken()
	if token == "" {
		return nil, fmt.Errorf("DATABASE_ABSTRACTOR_SERVICE_TOKEN not set")
	}
	req.Header.Set("Authorization", token)
	req.Header.Set("Content-Type", "application/json")

	c.logger.Info("Fetching MCP audit info", zap.String("url", url))

	resp, err := c.httpClient.Do(req)
	if err != nil {
		return nil, fmt.Errorf("failed to fetch MCP audit info: %w", err)
	}
	defer resp.Body.Close()

	body, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, fmt.Errorf("failed to read response body: %w", err)
	}

	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("failed to fetch MCP audit info, status: %d, body: %s", resp.StatusCode, string(body))
	}

	c.logger.Info("Successfully fetched MCP audit info",
		zap.Int("responseSize", len(body)),
		zap.String("responsePreview", string(body[:min(len(body), 500)])))

	return body, nil
}

// FetchGuardrailEndpoints fetches API info records with guardrailSchema from database-abstractor
func (c *Client) FetchGuardrailEndpoints() ([]byte, error) {
	url := c.baseURL + "/fetchAgentProxyGuardrailEndpoints"

	requestBody := map[string]any{
		"updatedAfter": 0,
	}
	jsonBody, err := json.Marshal(requestBody)
	if err != nil {
		return nil, fmt.Errorf("failed to marshal request body: %w", err)
	}

	req, err := http.NewRequest("POST", url, bytes.NewBuffer(jsonBody))
	if err != nil {
		return nil, fmt.Errorf("failed to create request: %w", err)
	}

	token := auth.GetDatabaseAbstractorServiceToken()
	if token == "" {
		return nil, fmt.Errorf("DATABASE_ABSTRACTOR_SERVICE_TOKEN not set")
	}
	req.Header.Set("Authorization", token)
	req.Header.Set("Content-Type", "application/json")

	c.logger.Info("Fetching guardrail endpoints", zap.String("url", url))

	resp, err := c.httpClient.Do(req)
	if err != nil {
		return nil, fmt.Errorf("failed to fetch guardrail endpoints: %w", err)
	}
	defer resp.Body.Close()

	body, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, fmt.Errorf("failed to read response body: %w", err)
	}

	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("failed to fetch guardrail endpoints, status: %d, body: %s", resp.StatusCode, string(body))
	}

	c.logger.Info("Successfully fetched guardrail endpoints",
		zap.Int("responseSize", len(body)),
		zap.String("responsePreview", string(body[:min(len(body), 500)])))

	return body, nil
}

// FetchApiCollections fetches all API collections (with their tags) from database-abstractor
func (c *Client) FetchApiCollections() ([]byte, error) {
	url := c.baseURL + "/fetchAllApiCollections"

	req, err := http.NewRequest("POST", url, bytes.NewBuffer([]byte("{}")))
	if err != nil {
		return nil, fmt.Errorf("failed to create request: %w", err)
	}

	token := auth.GetDatabaseAbstractorServiceToken()
	if token == "" {
		return nil, fmt.Errorf("DATABASE_ABSTRACTOR_SERVICE_TOKEN not set")
	}
	req.Header.Set("Authorization", token)
	req.Header.Set("Content-Type", "application/json")

	c.logger.Info("Fetching API collections", zap.String("url", url))

	resp, err := c.httpClient.Do(req)
	if err != nil {
		return nil, fmt.Errorf("failed to fetch API collections: %w", err)
	}
	defer resp.Body.Close()

	body, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, fmt.Errorf("failed to read response body: %w", err)
	}

	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("failed to fetch API collections, status: %d, body: %s", resp.StatusCode, string(body))
	}

	c.logger.Info("Successfully fetched API collections",
		zap.Int("responseSize", len(body)),
		zap.String("responsePreview", string(body[:min(len(body), 500)])))

	return body, nil
}

// SendRequest sends a generic request to database-abstractor service
func (c *Client) SendRequest(method, endpoint string, body interface{}) ([]byte, error) {
	return c.sendRequest(context.Background(), method, endpoint, body)
}

func (c *Client) sendRequest(ctx context.Context, method, endpoint string, body any) ([]byte, error) {
	url := c.baseURL + endpoint

	var reqBody io.Reader
	if body != nil {
		jsonData, err := json.Marshal(body)
		if err != nil {
			return nil, fmt.Errorf("failed to marshal request body: %w", err)
		}
		reqBody = bytes.NewBuffer(jsonData)
	}

	req, err := http.NewRequestWithContext(ctx, method, url, reqBody)
	if err != nil {
		return nil, fmt.Errorf("failed to create request: %w", err)
	}

	// Add JWT token to Authorization header
	token := auth.GetDatabaseAbstractorServiceToken()
	if token == "" {
		return nil, fmt.Errorf("DATABASE_ABSTRACTOR_SERVICE_TOKEN not set")
	}
	req.Header.Set("Authorization", token)
	req.Header.Set("Content-Type", "application/json")

	resp, err := c.httpClient.Do(req)
	if err != nil {
		return nil, fmt.Errorf("failed to send request: %w", err)
	}
	defer resp.Body.Close()

	respBody, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, fmt.Errorf("failed to read response body: %w", err)
	}

	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("request failed with status %d: %s", resp.StatusCode, string(respBody))
	}

	return respBody, nil
}

// FetchOrgEmailDomains fetches the email domains of the users in this account.
func (c *Client) FetchOrgEmailDomains() ([]string, error) {
	body, err := c.SendRequest("POST", "/fetchOrgEmailDomains", map[string]any{})
	if err != nil {
		return nil, fmt.Errorf("fetchOrgEmailDomains: %w", err)
	}
	var resp struct {
		OrgEmailDomains []string `json:"orgEmailDomains"`
	}
	if err := json.Unmarshal(body, &resp); err != nil {
		return nil, fmt.Errorf("fetchOrgEmailDomains: %w", err)
	}
	return resp.OrgEmailDomains, nil
}

// IngestMetrics sends accumulated latency metrics to the database-abstractor for persistence.
// accountId is included in each MetricData object so the receiver can route to the correct account DB.
func (c *Client) IngestMetrics(metrics []interface{}) error {
	payload := map[string]interface{}{
		"metricData": metrics,
	}
	_, err := c.SendRequest("POST", "/ingestMetricsData", payload)
	if err != nil {
		return fmt.Errorf("ingestMetrics: %w", err)
	}
	return nil
}

func (c *Client) FetchMcpAllowedHostList() ([]byte, error) {
	url := c.baseURL + "/fetchMcpAllowlist"

	requestBody := map[string]any{
		"timestamp": 0,
	}

	jsonBody, err := json.Marshal(requestBody)
	if err != nil {
		return nil, fmt.Errorf("failed to marshal request body: %w", err)
	}

	req, err := http.NewRequest("POST", url, bytes.NewBuffer(jsonBody))
	if err != nil {
		return nil, fmt.Errorf("failed to create request: %w", err)
	}
	token := auth.GetDatabaseAbstractorServiceToken()
	if token == "" {
		return nil, fmt.Errorf("DATABASE_ABSTRACTOR_SERVICE_TOKEN not set")
	}
	req.Header.Set("Authorization", token)
	req.Header.Set("Content-Type", "application/json")

	resp, err := c.httpClient.Do(req)
	if err != nil {
		return nil, fmt.Errorf("failed to fetch MCP allowed host list: %w", err)
	}
	defer resp.Body.Close()

	body, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, fmt.Errorf("failed to read response body: %w", err)
	}
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("failed to fetch MCP allowed host list, status: %d, body: %s", resp.StatusCode, string(body))
	}

	c.logger.Info("Successfully fetched MCP allowed host list",
		zap.Int("responseSize", len(body)),
		zap.String("responsePreview", string(body[:min(len(body), 500)])))

	return body, nil
}

func (c *Client) FetchTranslation(ctx context.Context, key localization.Key) (string, error) {
	data, err := c.sendRequest(ctx, http.MethodPost, "/fetchGuardrailTranslation", key)
	if err != nil {
		return "", err
	}
	var result struct {
		TranslatedMessage string `json:"translatedMessage"`
	}
	if err = json.Unmarshal(data, &result); err != nil {
		return "", err
	}
	return result.TranslatedMessage, nil
}

func (c *Client) SaveTranslation(ctx context.Context, key localization.Key, message string) error {
	_, err := c.sendRequest(ctx, http.MethodPost, "/saveGuardrailTranslation", struct {
		localization.Key
		TranslatedMessage string `json:"translatedMessage"`
	}{key, message})
	return err
}
