package handlers

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"strconv"
	"time"

	"github.com/akto-api-security/guardrails-service/models"
	"github.com/akto-api-security/guardrails-service/pkg/auth"
	"github.com/akto-api-security/guardrails-service/pkg/drift"
	"github.com/akto-api-security/guardrails-service/pkg/validator"
	"github.com/gin-gonic/gin"
	"go.uber.org/zap"
)

const maxEndpointObservationBytes = 128 * 1024

type traceStateRecorder interface {
	Record(context.Context, int, string, drift.TraceEvent, time.Time) (drift.UpdateStatus, error)
}

type toolGate interface {
	Decide(context.Context, int, string, drift.TraceEvent, drift.PolicyGroup) drift.Decision
}

type traceAuditor interface {
	Submit(int, string, drift.TraceEvent, []string, func(string, string)) string
}

type endpointObservation struct {
	IP              string `json:"ip"`
	Method          string `json:"method"`
	Path            string `json:"path"`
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
	if !drift.Active() {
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
	status, stateStatus, _ := h.recordEndpointHook(c.Request.Context(), strconv.Itoa(account), account, sessionID, event, err, "ingestion",
		hookRequest{headers: req.RequestHeaders, tag: req.Tag, payload: req.RequestPayload, ip: req.IP, path: req.Path, method: req.Method}, start)
	if status == "unsupported_event" || err != nil {
		c.JSON(http.StatusUnprocessableEntity, gin.H{"status": status})
		return
	}
	c.JSON(http.StatusAccepted, gin.H{"status": status, "state_status": stateStatus})
}

// observeEndpointHook returns the check the answer must wait on, or nil.
func (h *ValidationHandler) observeEndpointHook(ctx context.Context, account string, verifiedAccount int, req *models.ValidateRequestParams, response string, responseSide bool) *driftCheck {
	if !drift.Active() {
		return nil
	}

	start := time.Now()
	sessionID, event, err := drift.ParseEndpointHook(req.Tag, req.RequestHeaders, req.RequestPayload, response, req.Time, responseSide)
	_, _, check := h.recordEndpointHook(ctx, account, verifiedAccount, sessionID, event, err, "inline",
		hookRequest{headers: req.RequestHeaders, tag: req.Tag, payload: req.RequestPayload, ip: req.IP, path: req.Path, method: req.Method}, start)
	return check
}

func (h *ValidationHandler) recordEndpointHook(ctx context.Context, account string, verifiedAccount int, sessionID string, event drift.TraceEvent, err error, delivery string, request hookRequest, start time.Time) (status, stateStatus string, check *driftCheck) {
	status = "observed"
	switch {
	case err != nil:
		status = err.Error()
	case event.Kind == "":
		if delivery == "inline" {
			return "unsupported_event", "not_attempted", nil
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
	proposed := event.Kind == drift.ToolProposed
	stored := stateStatus == string(drift.UpdateApplied)
	// A retried call is enforced again, and gets the verdict it got the first time.
	retried := drift.Enforcing() && proposed && stateStatus == string(drift.UpdateDuplicate)
	skips := h.pathSkipped != nil && h.pathSkipped(request.headers, request.path)
	if (stored || retried) && h.rogueAgentPolicy != nil && !skips {
		boundary := event.Kind == drift.PromptSubmitted || event.Kind == drift.TraceStopped
		configured := (boundary && h.taskCapture != nil) ||
			(proposed && h.intentGate != nil) ||
			(boundary && h.traceAuditor != nil)
		if configured {
			scope := validator.RogueAgentCall
			if boundary {
				scope = validator.RogueAgentCapture
			}
			policy, groups := h.rogueAgentPolicy(request.headers, request.tag, scope)
			fields = append(fields, zap.String("rogue_agent_policy", policy))
			if policy == "enabled" {
				if event.Kind == drift.PromptSubmitted && h.taskCapture != nil {
					fields = append(fields, zap.Bool("prompt_truncated", event.PromptTruncated),
						zap.String("task_capture_submission", h.taskCapture.Submit(verifiedAccount, sessionID, event)))
				}
				if event.Kind == drift.TraceStopped && h.taskCapture != nil {
					fields = append(fields, zap.String("reply_capture_submission", h.taskCapture.Submit(verifiedAccount, sessionID, event)))
				}
				if proposed && h.intentGate != nil {
					check = h.checkProposal(verifiedAccount, sessionID, event, groups, request, delivery == "inline", start)
					fields = append(fields, zap.Bool("verdict_awaited", check != nil))
				}
			}
			if boundary && h.traceAuditor != nil {
				policy, groups = h.rogueAgentPolicy(request.headers, request.tag, validator.RogueAgentTurnEnd)
				if policy == "enabled" {
					fields = append(fields, zap.String("async_audit_submission", h.traceAuditor.Submit(verifiedAccount, sessionID, event,
						mergedInstructions(groups), h.auditReporter(verifiedAccount, sessionID, event.Source, groups, request))))
				} else {
					fields = append(fields, zap.String("async_audit_policy", policy))
				}
			}
		}
	} else if drift.Enforcing() && proposed && status == "observed" && !stored && !retried && !skips && h.rogueAgentPolicy != nil {
		// Without stored state the call cannot be judged, so count it as unchecked.
		_, groups := h.rogueAgentPolicy(request.headers, request.tag, validator.RogueAgentCall)
		for _, group := range groups {
			h.skipUnchecked(verifiedAccount, group.Name, "state_"+stateStatus)
		}
	}
	if err == nil {
		if action, ok := drift.Reduce(event); ok {
			fields = append(fields, zap.String("operation", string(action.Operation)),
				zap.String("outcome", string(action.Outcome)), zap.Bool("mcp", action.IsMCP), zap.Strings("signals", action.Signals))
		}
	}
	h.logger.Info("drift_event", append(fields, zap.Duration("duration", time.Since(start)))...)
	return status, stateStatus, check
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
