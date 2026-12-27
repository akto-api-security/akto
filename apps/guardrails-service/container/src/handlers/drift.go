package handlers

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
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

type traceStateRecorder interface {
	Record(context.Context, int, string, drift.TraceEvent, time.Time) (drift.UpdateStatus, error)
}

type toolGate interface {
	Evaluate(context.Context, int, string, drift.TraceEvent, []string, time.Time) drift.GateResult
}

type traceAuditor interface {
	Submit(int, string, drift.TraceEvent, []string) string
}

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
	status, stateStatus := h.recordEndpointHook(c.Request.Context(), strconv.Itoa(account), account, sessionID, event, err, "ingestion", req.RequestHeaders, req.Tag, start)
	if status == "unsupported_event" || err != nil {
		c.JSON(http.StatusUnprocessableEntity, gin.H{"status": status})
		return
	}
	c.JSON(http.StatusAccepted, gin.H{"status": status, "state_status": stateStatus})
}

func (h *ValidationHandler) observeEndpointHook(ctx context.Context, account string, verifiedAccount int, req *models.ValidateRequestParams, response string, responseSide bool) {
	if os.Getenv("INTENT_DRIFT_MODE") != "shadow" {
		return
	}

	start := time.Now()
	sessionID, event, err := drift.ParseEndpointHook(req.Tag, req.RequestHeaders, req.RequestPayload, response, req.Time, responseSide)
	h.recordEndpointHook(ctx, account, verifiedAccount, sessionID, event, err, "inline", req.RequestHeaders, req.Tag, start)
}

func (h *ValidationHandler) recordEndpointHook(ctx context.Context, account string, verifiedAccount int, sessionID string, event drift.TraceEvent, err error, delivery, requestHeaders, tag string, start time.Time) (status, stateStatus string) {
	status = "observed"
	switch {
	case err != nil:
		status = err.Error()
	case event.Kind == "":
		if delivery == "inline" {
			return "unsupported_event", "not_attempted"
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

	stateStatus = "not_attempted"
	if status == "observed" {
		stateStatus = h.recordTraceState(ctx, verifiedAccount, sessionID, event, start)
	}
	fields := []zap.Field{
		zap.String("source", "endpoint_hook"),
		zap.String("delivery", delivery),
		zap.String("connector", event.Source),
		zap.String("account", account),
		zap.String("kind", string(event.Kind)),
		zap.String("compaction_phase", event.CompactionPhase),
		zap.String("status", status),
		zap.String("state_status", stateStatus),
		zap.Bool("event_time_present", event.EventTimeMS > 0),
		zap.Bool("message_id_present", event.MessageID != ""),
	}
	fields = append(fields, drift.LogRefs(verifiedAccount, sessionID, event)...)
	if stateStatus == string(drift.UpdateApplied) && h.rogueAgentPolicy != nil {
		boundary := event.Kind == drift.PromptSubmitted || event.Kind == drift.TraceStopped
		configured := (boundary && h.taskCapture != nil) ||
			(event.Kind == drift.ToolProposed && h.intentGate != nil) ||
			(boundary && h.traceAuditor != nil)
		if configured {
			policy, instructions := h.rogueAgentPolicy(verifiedAccount, requestHeaders, tag, event.Kind == drift.TraceStopped)
			fields = append(fields, zap.String("rogue_agent_policy", policy))
			if policy == "enabled" {
				if event.Kind == drift.PromptSubmitted && h.taskCapture != nil {
					fields = append(fields, zap.Bool("prompt_truncated", event.PromptTruncated),
						zap.String("task_capture_submission", h.taskCapture.Submit(verifiedAccount, sessionID, event)))
				}
				if event.Kind == drift.TraceStopped && h.taskCapture != nil {
					fields = append(fields, zap.String("reply_capture_submission", h.taskCapture.Submit(verifiedAccount, sessionID, event)))
				}
				if event.Kind == drift.ToolProposed && h.intentGate != nil {
					gate := h.intentGate.Evaluate(ctx, verifiedAccount, sessionID, event, instructions, start)
					fields = append(fields, zap.String("intent_gate_decision", gate.Decision),
						zap.String("intent_gate_reason", gate.Reason), zap.String("task_status", gate.TaskStatus))
					if gate.JudgeSubmission != "" {
						fields = append(fields, zap.String("realtime_judge_submission", gate.JudgeSubmission))
					}
				}
			}
			if boundary && h.traceAuditor != nil {
				if event.Kind == drift.PromptSubmitted {
					policy, instructions = h.rogueAgentPolicy(verifiedAccount, requestHeaders, tag, true)
				}
				if policy == "enabled" {
					fields = append(fields, zap.String("async_audit_submission", h.traceAuditor.Submit(verifiedAccount, sessionID, event, instructions)))
				} else {
					fields = append(fields, zap.String("async_audit_policy", policy))
				}
			}
		}
	}
	if err == nil {
		if action, ok := drift.Reduce(event); ok {
			fields = append(fields, zap.String("operation", string(action.Operation)),
				zap.String("outcome", string(action.Outcome)), zap.Bool("mcp", action.IsMCP), zap.Strings("signals", action.Signals))
		}
	}
	h.logger.Info("drift_event", append(fields, zap.Duration("duration", time.Since(start)))...)
	return status, stateStatus
}

func (h *ValidationHandler) recordTraceState(ctx context.Context, account int, sessionID string, event drift.TraceEvent, receivedAt time.Time) string {
	if account <= 0 {
		return "account_unverified"
	}
	if h.driftStore == nil {
		return "unconfigured"
	}
	result, err := h.driftStore.Record(ctx, account, sessionID, event, receivedAt)
	var networkError net.Error
	switch {
	case err == nil:
		return string(result)
	case errors.Is(err, drift.ErrStateConflict):
		return "contention"
	case errors.Is(err, drift.ErrStateCorrupt):
		return "corrupt"
	case errors.Is(err, context.Canceled):
		return "canceled"
	case errors.Is(err, context.DeadlineExceeded), errors.As(err, &networkError) && networkError.Timeout():
		return "timeout"
	default:
		return "redis_error"
	}
}
