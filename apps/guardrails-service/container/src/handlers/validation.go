package handlers

import (
	"context"
	"fmt"
	"net/http"
	"strconv"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/models"
	"github.com/akto-api-security/guardrails-service/pkg/auth"
	"github.com/akto-api-security/guardrails-service/pkg/config"
	"github.com/akto-api-security/guardrails-service/pkg/drift"
	"github.com/akto-api-security/guardrails-service/pkg/filecache"
	"github.com/akto-api-security/guardrails-service/pkg/fileprocessor"
	"github.com/akto-api-security/guardrails-service/pkg/metrics"
	"github.com/akto-api-security/guardrails-service/pkg/session"
	"github.com/akto-api-security/guardrails-service/pkg/slack"
	"github.com/akto-api-security/guardrails-service/pkg/tokenusage"
	"github.com/akto-api-security/guardrails-service/pkg/validator"
	"github.com/gin-gonic/gin"
	"go.uber.org/zap"
)

// applyAuthenticatedAccount overrides the caller-supplied akto_account_id with
// the JWT accountId verified by the auth middleware, falling back to the
// accountId claim of DATABASE_ABSTRACTOR_SERVICE_TOKEN — the tenant every
// policy fetch already runs under. The body field is untrusted, so cache
// partitioning, metrics, and logging must key off a deployment-owned identity;
// the body value survives only when neither source is available (local/dev).
// The return value contains only an authenticated or deployment-owned account.
func applyAuthenticatedAccount(c *gin.Context, params *models.ValidateRequestParams) string {
	if acct, ok := auth.AccountIDFromContext(c); ok {
		params.AktoAccountID = strconv.Itoa(acct)
		return params.AktoAccountID
	}
	acct := auth.AccountIDFromServiceToken()
	if acct != "" {
		params.AktoAccountID = acct
	}
	return acct
}

// ValidationHandler handles validation requests
type ValidationHandler struct {
	validatorService *validator.Service
	logger           *zap.Logger
	cfg              *config.Config
	fileRegistry     *fileprocessor.Registry
	metrics          *metrics.Accumulator
	policyGate       policyGate
	// fileCache remembers inspected, allowed files; nil turns it off. policyFingerprint scopes
	// its entries to the policies that apply, so a policy change misses the cache.
	fileCache         filecache.Store
	driftStore        traceStateRecorder
	taskCapture       *drift.TaskCapture
	intentGate        toolGate
	traceAuditor      traceAuditor
	rogueAgentOn      func() bool
	rogueAgentPolicy  func(string, string, validator.RogueAgentScope) (string, []drift.PolicyGroup)
	pathSkipped       func(requestHeaders, path string) bool
	marks             findingMarks
	reportFinding     func(context.Context, rogueFinding) error
	recordSkip        mcp.SkipRecorder
	policyFingerprint policyFingerprint
	// validateFileChunk checks one chunk of a file's text (validator.Service.ValidateRequest).
	validateFileChunk fileRequestValidator
}

// policyGate mirrors validator.Service.HasApplicablePolicies.
type policyGate func(contextSource, requestHeaders, tag string) (bool, error)

// policyFingerprint mirrors validator.Service.ApplicablePoliciesFingerprint.
type policyFingerprint func(contextSource, requestHeaders, tag string) (string, error)

// NewValidationHandler creates a new validation handler
func NewValidationHandler(validatorService *validator.Service, logger *zap.Logger, cfg *config.Config, fileRegistry *fileprocessor.Registry, acc *metrics.Accumulator, fileCache filecache.Store, driftStore *drift.StateStore, taskCapture *drift.TaskCapture, intentGate *drift.IntentGate, auditor *drift.TraceAuditor) *ValidationHandler {
	h := &ValidationHandler{
		validatorService: validatorService,
		logger:           logger,
		cfg:              cfg,
		fileRegistry:     fileRegistry,
		metrics:          acc,
		fileCache:        fileCache,
		taskCapture:      taskCapture,
		reportFinding:    reportRogueThreat,
	}
	if driftStore != nil {
		h.driftStore = driftStore
	}
	if intentGate != nil {
		h.intentGate = intentGate
	}
	if auditor != nil {
		h.traceAuditor = auditor
	}
	if validatorService != nil {
		h.rogueAgentOn = validatorService.RogueAgentConfigured
		h.rogueAgentPolicy = validatorService.RogueAgentPolicies
		h.pathSkipped = validatorService.SkipsPath
		h.policyGate = validatorService.HasApplicablePolicies
		h.policyFingerprint = validatorService.ApplicablePoliciesFingerprint
		h.validateFileChunk = validatorService.ValidateRequest
	}
	return h
}

// IngestData handles batch data ingestion and validation
// Similar to IngestionAction.ingestData() in mini-runtime-service
func (h *ValidationHandler) IngestData(c *gin.Context) {
	var req models.ValidationRequest

	if err := c.ShouldBindJSON(&req); err != nil {
		h.logger.Error("Failed to parse request", zap.Error(err))
		c.JSON(http.StatusBadRequest, models.ValidationResponse{
			Success: false,
			Result:  "ERROR",
			Errors:  []string{"Invalid request format: " + err.Error()},
		})
		return
	}

	h.logger.Debug("IngestData - received contextSource from request",
		zap.String("contextSource", req.ContextSource),
		zap.Int("batchSize", len(req.BatchData)))

	h.logger.Info("Received batch data",
		zap.Int("size", len(req.BatchData)),
		zap.String("contextSource", req.ContextSource))

	// Default skipThreat to false if not provided
	skipThreat := false
	if req.SkipThreat != nil {
		skipThreat = *req.SkipThreat
	}

	// Validate the batch with optional contextSource and skipThreat
	results, err := h.validatorService.ValidateBatch(c.Request.Context(), req.BatchData, req.ContextSource, skipThreat)
	if err != nil {
		h.logger.Error("Failed to validate batch", zap.Error(err))
		c.JSON(http.StatusInternalServerError, models.ValidationResponse{
			Success: false,
			Result:  "ERROR",
			Errors:  []string{"Validation failed: " + err.Error()},
		})
		return
	}

	// Check if any validation failed
	hasBlockedRequests := false
	hasBlockedResponses := false
	for _, result := range results {
		if !result.RequestAllowed {
			hasBlockedRequests = true
		}
		if !result.ResponseAllowed {
			hasBlockedResponses = true
		}
	}

	if hasBlockedRequests || hasBlockedResponses {
		h.logger.Warn("Some payloads were blocked",
			zap.Bool("hasBlockedRequests", hasBlockedRequests),
			zap.Bool("hasBlockedResponses", hasBlockedResponses))
	}

	h.logger.Info("IngestData - completed",
		zap.Int("batchSize", len(req.BatchData)),
		zap.String("contextSource", req.ContextSource))

	// Return success response with validation results
	c.JSON(http.StatusOK, gin.H{
		"success": true,
		"result":  "SUCCESS",
		"results": results,
	})
}

// driftAccount is the account detection runs under: the caller's verified account, else the
// deployment's, as for policies and threat reports. A client-supplied id is never used.
func driftAccount(c *gin.Context) int {
	if account, ok := auth.AccountIDFromContext(c); ok {
		return account
	}
	account, _ := strconv.Atoi(auth.AccountIDFromServiceToken())
	return account
}

// ValidateRequest validates a single request payload
func (h *ValidationHandler) ValidateRequest(c *gin.Context) {
	start := time.Now()
	var req models.ValidateRequestParams

	if err := c.ShouldBindJSON(&req); err != nil {
		h.logger.Error("ValidateRequest - invalid request format",
			zap.Error(err),
			zap.Int64("latencyMs", time.Since(start).Milliseconds()))
		alertMsg := fmt.Sprintf("[guardrails] /validate/request - invalid request format: %s", err.Error())
		slack.SendAlert(h.logger, alertMsg)
		c.JSON(http.StatusBadRequest, gin.H{
			"error": "Invalid request format",
		})
		return
	}

	applyAuthenticatedAccount(c, &req)

	if req.ActivityID != "" {
		h.checkHumanApprovalStatus(c, req.ActivityID)
		return
	}

	check := h.observeEndpointHook(c.Request.Context(), driftAccount(c), &req, "", false)

	// A failed tool call has already run. Its hook is sent only so detection sees the failure, so
	// no other rule reads it.
	if drift.IsToolFailure(req.Tag, req.RequestHeaders) {
		c.JSON(http.StatusOK, &mcp.ValidationResult{Allowed: true})
		return
	}

	if req.RequestPayload == "" {
		h.logger.Error("ValidateRequest - missing requestPayload",
			zap.Int64("latencyMs", time.Since(start).Milliseconds()))
		alertMsg := "[guardrails] /validate/request - missing requestPayload"
		slack.SendAlert(h.logger, alertMsg)
		c.JSON(http.StatusOK, &mcp.ValidationResult{
			Allowed:         true,
			Modified:        false,
			ModifiedPayload: "",
			Reason:          "No request body provided",
			Metadata:        types.ThreatMetadata{},
			Behaviour:       "",
		})
		return
	}

	// Extract session and request IDs from headers (falling back to the body's
	// requestHeaders JSON for traffic forwarded via /api/http-proxy).
	sessionID, requestID := session.ExtractSessionIDsFromRequest(c.Request, req.RequestHeaders, req.RequestPayload)

	go slack.SendAlert(h.logger, fmt.Sprintf("[guardrails] Request received for guardrailing | Path: %s | Method: %s | Account: %s | Session: %s | Payload: %.300s",
		req.Path, req.Method, req.AktoAccountID, sessionID, req.RequestPayload))

	h.logger.Info("ValidateRequest - received request",
		zap.String("path", req.Path),
		zap.String("method", req.Method),
		zap.String("account", req.AktoAccountID),
		zap.String("contextSource", req.ContextSource),
		zap.String("sessionID", sessionID),
		zap.String("requestID", requestID),
		zap.String("ip", req.IP),
		zap.String("destIp", req.DestIP),
		zap.String("statusCode", req.StatusCode),
		zap.String("source", req.Source),
		zap.String("direction", req.Direction),
		zap.String("tag", req.Tag),
		zap.String("aktoVxlanId", req.AktoVxlanID),
		zap.Bool("hasRequestHeaders", req.RequestHeaders != ""),
		zap.Bool("hasResponseHeaders", req.ResponseHeaders != ""),
		zap.Bool("hasResponsePayload", req.ResponsePayload != ""),
		zap.Bool("hasMetadata", req.Metadata != ""))

	// Measure only the guardrail validation work for the P95 metric, excluding
	// JSON binding, session extraction and logging overhead captured by `start`.
	valStart := time.Now()
	usageCtx, usage := tokenusage.Collect(c.Request.Context())
	result, activityID, err := h.validatorService.ValidateRequest(usageCtx, &req, sessionID, requestID)
	usage.WriteHeaders(c.Writer.Header())
	valLatency := time.Since(valStart)
	if err != nil {
		if h.metrics != nil && req.AktoAccountID != "" {
			h.metrics.RecordRequest(req.AktoAccountID, valLatency.Nanoseconds())
		}
		h.logger.Error("ValidateRequest failed",
			zap.String("path", req.Path),
			zap.String("method", req.Method),
			zap.String("account", req.AktoAccountID),
			zap.String("contextSource", req.ContextSource),
			zap.String("sessionID", sessionID),
			zap.Int64("latencyMs", time.Since(start).Milliseconds()),
			zap.Error(err))
		alertMsg := fmt.Sprintf("[guardrails] /validate/request failed - path: %s, method: %s, account: %s, contextSource: %s, sessionID: %s, error: %s",
			req.Path, req.Method, req.AktoAccountID, req.ContextSource, sessionID, err.Error())
		slack.SendAlert(h.logger, alertMsg)
		c.JSON(http.StatusInternalServerError, gin.H{
			"error": "Validation failed",
		})
		return
	}

	result, activityID = check.apply(result, activityID)

	h.logger.Info("ValidateRequest - completed",
		zap.String("path", req.Path),
		zap.String("method", req.Method),
		zap.String("account", req.AktoAccountID),
		zap.String("sessionID", sessionID),
		zap.Bool("allowed", result.Allowed),
		zap.Bool("modified", result.Modified),
		zap.String("behaviour", result.Behaviour),
		zap.Int64("latencyMs", time.Since(start).Milliseconds()),
		zap.Int64("validationMs", valLatency.Milliseconds()))

	if h.metrics != nil && req.AktoAccountID != "" {
		h.metrics.RecordRequest(req.AktoAccountID, valLatency.Nanoseconds())
	}

	status := "ALLOWED"
	if !result.Allowed {
		status = "BLOCKED"
	}
	go slack.SendAlert(h.logger, fmt.Sprintf("[guardrails] Request %s | Path: %s | Method: %s | Account: %s | Session: %s | Modified: %v | Payload: %.300s",
		status, req.Path, req.Method, req.AktoAccountID, sessionID, result.Modified, req.RequestPayload))

	if activityID != "" {
		c.JSON(http.StatusOK, models.PendingApprovalResponse{
			Allowed:    false,
			Behaviour:  result.Behaviour,
			Status:     "pending",
			ActivityID: activityID,
			Reason:     result.Reason,
			Modified:   result.Modified,
		})
		return
	}

	c.JSON(http.StatusOK, result)
}

// ValidateRequestWithPolicy validates a single request payload with a provided policy (for playground testing)
func (h *ValidationHandler) ValidateRequestWithPolicy(c *gin.Context) {
	var req struct {
		Payload       string                `json:"payload" binding:"required"`
		ContextSource string                `json:"contextSource,omitempty"`   // Optional context source
		SkipThreat    *bool                 `json:"skipThreat,omitempty"`      // Optional: skip threat reporting to TBS (default: false)
		Policy        *mcp.GuardrailsPolicy `json:"policy" binding:"required"` // Required: policy for playground testing
	}

	if err := c.ShouldBindJSON(&req); err != nil {
		h.logger.Error("ValidateRequestWithPolicy - invalid request format", zap.Error(err))
		c.JSON(http.StatusBadRequest, gin.H{
			"error": "Invalid request format",
		})
		return
	}

	h.logger.Info("ValidateRequestWithPolicy - received request",
		zap.String("contextSource", req.ContextSource),
		zap.String("policyName", req.Policy.Name))

	sessionID, requestID := session.ExtractSessionIDsFromRequest(c.Request, "", req.Payload)

	// Default skipThreat to false if not provided
	skipThreat := false
	if req.SkipThreat != nil {
		skipThreat = *req.SkipThreat
	}

	result, err := h.validatorService.ValidateRequestWithPolicy(
		c.Request.Context(),
		req.Payload,
		req.ContextSource,
		sessionID,
		requestID,
		skipThreat,
		req.Policy,
	)
	if err != nil {
		h.logger.Error("ValidateRequestWithPolicy failed",
			zap.String("contextSource", req.ContextSource),
			zap.String("policyName", req.Policy.Name),
			zap.String("sessionID", sessionID),
			zap.Error(err))
		c.JSON(http.StatusInternalServerError, gin.H{
			"error": "Validation failed",
		})
		return
	}

	h.logger.Info("ValidateRequestWithPolicy - completed",
		zap.String("contextSource", req.ContextSource),
		zap.String("policyName", req.Policy.Name),
		zap.String("sessionID", sessionID),
		zap.Bool("allowed", result.Allowed),
		zap.Bool("modified", result.Modified))

	c.JSON(http.StatusOK, result)
}

// maxReplayItems caps one replay batch. The dashboard pages through its violation
// window in chunks so it can render progress; keeping batches small also bounds
// the request body and the scanner fan-out per call.
const maxReplayItems = 25

// ReplayWithPolicy re-evaluates recorded violations against a supplied policy and
// returns one verdict per item. Used by the dashboard to show the impact of a
// policy edit on violations already detected. Never reports threats.
func (h *ValidationHandler) ReplayWithPolicy(c *gin.Context) {
	var req struct {
		Policy *mcp.GuardrailsPolicy `json:"policy" binding:"required"`
		// BaselinePolicy is the currently-saved policy. When present, each item is evaluated
		// against both and the response carries both verdicts, so the caller can show
		// "current catches N, your edit catches M" over identical payloads. Optional: callers
		// that already hold a cached baseline count omit it and pay for one evaluation.
		BaselinePolicy *mcp.GuardrailsPolicy  `json:"baselinePolicy,omitempty"`
		ContextSource  string                 `json:"contextSource,omitempty"`
		Items          []validator.ReplayItem `json:"items" binding:"required,min=1"`
		// IncludeDetectionDetails additionally populates category/subCategory/severity on each
		// detected verdict, for a caller that persists a real malicious_events record from the
		// replay (e.g. a backfill job) rather than just showing a detected/not-detected count.
		// Omitted by the dashboard's compare feature, which sees identical behavior to before.
		IncludeDetectionDetails bool `json:"includeDetectionDetails,omitempty"`
	}

	if err := c.ShouldBindJSON(&req); err != nil {
		h.logger.Error("ReplayWithPolicy - invalid request format", zap.Error(err))
		c.JSON(http.StatusBadRequest, gin.H{"error": "Invalid request format"})
		return
	}

	if len(req.Items) > maxReplayItems {
		h.logger.Warn("ReplayWithPolicy - batch too large",
			zap.Int("items", len(req.Items)), zap.Int("max", maxReplayItems))
		c.JSON(http.StatusBadRequest, gin.H{
			"error": fmt.Sprintf("at most %d items per request", maxReplayItems),
		})
		return
	}

	verdicts, err := h.validatorService.ReplayWithPolicy(
		c.Request.Context(), req.Items, req.Policy, req.BaselinePolicy, req.ContextSource, req.IncludeDetectionDetails)
	if err != nil {
		h.logger.Error("ReplayWithPolicy failed",
			zap.String("policyName", req.Policy.Name),
			zap.String("contextSource", req.ContextSource),
			zap.Error(err))
		c.JSON(http.StatusInternalServerError, gin.H{"error": "Replay failed"})
		return
	}

	detected, baselineDetected, skipped := 0, 0, 0
	for _, v := range verdicts {
		switch {
		case v.SkipReason != "":
			skipped++
		default:
			if v.Detected {
				detected++
			}
			if v.BaselineDetected {
				baselineDetected++
			}
		}
	}

	h.logger.Info("ReplayWithPolicy - completed",
		zap.String("policyName", req.Policy.Name),
		zap.String("contextSource", req.ContextSource),
		zap.Int("items", len(req.Items)),
		zap.Int("detected", detected),
		zap.Int("baselineDetected", baselineDetected),
		zap.Int("skipped", skipped))

	c.JSON(http.StatusOK, gin.H{"verdicts": verdicts})
}

// ValidateResponse validates a single response payload
func (h *ValidationHandler) ValidateResponse(c *gin.Context) {
	start := time.Now()
	var req models.ValidateRequestParams

	if err := c.ShouldBindJSON(&req); err != nil {
		h.logger.Error("ValidateResponse - invalid request format",
			zap.Error(err),
			zap.Int64("latencyMs", time.Since(start).Milliseconds()))
		alertMsg := fmt.Sprintf("[guardrails] /validate/response - invalid request format: %s", err.Error())
		slack.SendAlert(h.logger, alertMsg)
		c.JSON(http.StatusBadRequest, gin.H{
			"error": "Invalid request format",
		})
		return
	}

	applyAuthenticatedAccount(c, &req)

	if req.ActivityID != "" {
		h.checkHumanApprovalStatus(c, req.ActivityID)
		return
	}

	// Response body: prefer responsePayload; legacy field "payload" still supported (see models.ValidateRequestParams.LegacyPayload).
	responseBody := req.ResponsePayload
	if responseBody == "" {
		responseBody = req.LegacyPayload
	}
	h.observeEndpointHook(c.Request.Context(), driftAccount(c), &req, responseBody, true)
	if responseBody == "" {
		h.logger.Error("ValidateResponse - missing response body",
			zap.Int64("latencyMs", time.Since(start).Milliseconds()))
		alertMsg := "[guardrails] /validate/response - missing responsePayload or payload"
		slack.SendAlert(h.logger, alertMsg)
		c.JSON(http.StatusOK, &mcp.ValidationResult{
			Allowed:         true,
			Modified:        false,
			ModifiedPayload: "",
			Reason:          "No response body provided",
			Metadata:        types.ThreatMetadata{},
			Behaviour:       "",
		})
		return
	}

	sessionID, requestID := session.ExtractSessionIDsFromRequest(c.Request, req.RequestHeaders, req.RequestPayload)

	go slack.SendAlert(h.logger, fmt.Sprintf("[guardrails] Response received for guardrailing | Path: %s | Method: %s | Account: %s | Session: %s | Payload: %.300s",
		req.Path, req.Method, req.AktoAccountID, sessionID, responseBody))

	h.logger.Info("ValidateResponse - received request",
		zap.String("path", req.Path),
		zap.String("method", req.Method),
		zap.String("account", req.AktoAccountID),
		zap.String("contextSource", req.ContextSource),
		zap.String("sessionID", sessionID),
		zap.String("requestID", requestID),
		zap.String("ip", req.IP),
		zap.String("destIp", req.DestIP),
		zap.String("statusCode", req.StatusCode),
		zap.String("source", req.Source),
		zap.String("direction", req.Direction),
		zap.String("tag", req.Tag),
		zap.String("aktoVxlanId", req.AktoVxlanID),
		zap.Bool("hasRequestHeaders", req.RequestHeaders != ""),
		zap.Bool("hasResponseHeaders", req.ResponseHeaders != ""),
		zap.Bool("hasRequestPayload", req.RequestPayload != ""),
		zap.Bool("hasMetadata", req.Metadata != ""),
		zap.Bool("skipThreat", req.EffectiveSkipThreat()))

	// Measure only the guardrail validation work for the P95 metric, excluding
	// JSON binding, session extraction and logging overhead captured by `start`.
	valStart := time.Now()
	usageCtx, usage := tokenusage.Collect(c.Request.Context())
	result, activityID, err := h.validatorService.ValidateResponse(usageCtx, &req, responseBody, sessionID, requestID)
	usage.WriteHeaders(c.Writer.Header())
	valLatency := time.Since(valStart)
	if err != nil {
		if h.metrics != nil && req.AktoAccountID != "" {
			h.metrics.RecordResponse(req.AktoAccountID, valLatency.Nanoseconds())
		}
		h.logger.Error("ValidateResponse failed",
			zap.String("path", req.Path),
			zap.String("method", req.Method),
			zap.String("account", req.AktoAccountID),
			zap.String("contextSource", req.ContextSource),
			zap.String("sessionID", sessionID),
			zap.Int64("latencyMs", time.Since(start).Milliseconds()),
			zap.Error(err))
		alertMsg := fmt.Sprintf("[guardrails] /validate/response failed - path: %s, method: %s, account: %s, contextSource: %s, sessionID: %s, error: %s",
			req.Path, req.Method, req.AktoAccountID, req.ContextSource, sessionID, err.Error())
		slack.SendAlert(h.logger, alertMsg)
		c.JSON(http.StatusInternalServerError, gin.H{
			"error": "Validation failed",
		})
		return
	}

	h.logger.Info("ValidateResponse - completed",
		zap.String("path", req.Path),
		zap.String("method", req.Method),
		zap.String("account", req.AktoAccountID),
		zap.String("sessionID", sessionID),
		zap.Bool("allowed", result.Allowed),
		zap.Bool("modified", result.Modified),
		zap.String("behaviour", result.Behaviour),
		zap.Int64("latencyMs", time.Since(start).Milliseconds()),
		zap.Int64("validationMs", valLatency.Milliseconds()))

	if h.metrics != nil && req.AktoAccountID != "" {
		h.metrics.RecordResponse(req.AktoAccountID, valLatency.Nanoseconds())
	}

	responseStatus := "ALLOWED"
	if !result.Allowed {
		responseStatus = "BLOCKED"
	}
	go slack.SendAlert(h.logger, fmt.Sprintf("[guardrails] Response %s | Path: %s | Method: %s | Account: %s | Session: %s | Modified: %v | Payload: %.300s",
		responseStatus, req.Path, req.Method, req.AktoAccountID, sessionID, result.Modified, responseBody))

	if activityID != "" {
		c.JSON(http.StatusOK, models.PendingApprovalResponse{
			Allowed:    false,
			Behaviour:  result.Behaviour,
			Status:     "pending",
			ActivityID: activityID,
			Reason:     result.Reason,
			Modified:   result.Modified,
		})
		return
	}

	c.JSON(http.StatusOK, result)
}

// checkHumanApprovalStatus looks up a pending activity's status — reached via the same
// /validate/request and /validate/response endpoints whenever activityId is set.
func (h *ValidationHandler) checkHumanApprovalStatus(c *gin.Context, activityID string) {
	resp, err := h.validatorService.CheckHumanApprovalStatus(c.Request.Context(), activityID)
	if err != nil {
		h.logger.Error("checkHumanApprovalStatus failed",
			zap.String("activityId", activityID),
			zap.Error(err))
		c.JSON(http.StatusInternalServerError, gin.H{"error": "Poll failed"})
		return
	}

	c.JSON(http.StatusOK, resp)
}

// HealthCheck handles health check requests
func (h *ValidationHandler) HealthCheck(c *gin.Context) {
	c.JSON(http.StatusOK, gin.H{
		"success": true,
		"status":  "healthy",
	})
}

// BackpressureStatus returns the scan breaker's current window state, for
// diagnostics and load-test observability (mirrors agent-guard's status snapshot).
func (h *ValidationHandler) BackpressureStatus(c *gin.Context) {
	c.JSON(http.StatusOK, h.validatorService.BackpressureSnapshot())
}
