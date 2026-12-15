package handlers

import (
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"os"
	"strconv"
	"time"

	"github.com/akto-api-security/guardrails-service/models"
	"github.com/akto-api-security/guardrails-service/pkg/auth"
	"github.com/akto-api-security/guardrails-service/pkg/drift"
	"github.com/gin-gonic/gin"
	"go.uber.org/zap"
)

const maxEndpointObservationBytes = 128 * 1024

type endpointObservation struct {
	Tag             string `json:"tag"`
	RequestHeaders  string `json:"requestHeaders"`
	RequestPayload  string `json:"requestPayload"`
	ResponsePayload string `json:"responsePayload"`
	Time            string `json:"time"`
}

// ObserveEndpointHook receives asynchronous copies of ingestion-only events.
// It acknowledges intake independently of validation and has no verdict.
func (h *ValidationHandler) ObserveEndpointHook(c *gin.Context) {
	account, ok := auth.AccountIDFromContext(c)
	if !ok {
		c.JSON(http.StatusUnauthorized, gin.H{"status": "account_unavailable"})
		return
	}
	if os.Getenv("INTENT_DRIFT_MODE") != "shadow" {
		c.JSON(http.StatusServiceUnavailable, gin.H{"status": "shadow_disabled"})
		return
	}

	start := time.Now()
	var req endpointObservation
	body, err := io.ReadAll(http.MaxBytesReader(c.Writer, c.Request.Body, maxEndpointObservationBytes))
	if err != nil {
		var limit *http.MaxBytesError
		if errors.As(err, &limit) {
			c.JSON(http.StatusRequestEntityTooLarge, gin.H{"status": "payload_too_large"})
			return
		}
		c.JSON(http.StatusBadRequest, gin.H{"status": "invalid_envelope"})
		return
	}
	if err := json.Unmarshal(body, &req); err != nil {
		c.JSON(http.StatusBadRequest, gin.H{"status": "invalid_envelope"})
		return
	}
	sessionID, event, err := drift.ParseEndpointObservation(req.Tag, req.RequestHeaders, req.RequestPayload, req.ResponsePayload, req.Time)
	status := h.logEndpointHook(strconv.Itoa(account), sessionID, event, err, "ingestion", start)
	if status == "unsupported_event" || err != nil {
		c.JSON(http.StatusUnprocessableEntity, gin.H{"status": status})
		return
	}
	c.JSON(http.StatusAccepted, gin.H{"status": status})
}

func (h *ValidationHandler) observeEndpointHook(account string, req *models.ValidateRequestParams, response string, responseSide bool) {
	if os.Getenv("INTENT_DRIFT_MODE") != "shadow" {
		return
	}

	start := time.Now()
	sessionID, event, err := drift.ParseEndpointHook(req.Tag, req.RequestHeaders, req.RequestPayload, response, req.Time, responseSide)
	h.logEndpointHook(account, sessionID, event, err, "inline", start)
}

func (h *ValidationHandler) logEndpointHook(account, sessionID string, event drift.TraceEvent, err error, delivery string, start time.Time) string {
	status := "observed"
	switch {
	case err != nil:
		status = err.Error()
	case event.Kind == "":
		if delivery == "inline" {
			return "unsupported_event"
		}
		status = "unsupported_event"
	case account == "":
		status = "account_unavailable"
	case sessionID == "":
		status = "session_unavailable"
	case event.PromptID == "":
		status = "prompt_id_unavailable"
	case (event.Kind == drift.ToolProposed || event.Kind == drift.ToolCompleted || event.Kind == drift.ToolFailed) && event.ToolUseID == "":
		status = "tool_use_id_unavailable"
	}
	fields := []zap.Field{
		zap.String("source", "endpoint_hook"),
		zap.String("delivery", delivery),
		zap.String("connector", event.Source),
		zap.String("account", account),
		zap.String("kind", string(event.Kind)),
		zap.String("compaction_phase", event.CompactionPhase),
		zap.String("status", status),
		zap.Bool("event_time_present", event.EventTimeMS > 0),
		zap.Bool("message_id_present", event.MessageID != ""),
	}
	if err == nil {
		if action, ok := drift.Reduce(event); ok {
			fields = append(fields, zap.String("operation", string(action.Operation)),
				zap.String("outcome", string(action.Outcome)), zap.Bool("mcp", action.IsMCP))
		}
	}
	h.logger.Info("drift_event", append(fields, zap.Duration("duration", time.Since(start)))...)
	return status
}
