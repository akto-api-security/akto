package handlers

import (
	"context"
	"errors"
	"net"
	"time"

	"github.com/akto-api-security/guardrails-service/models"
	"github.com/akto-api-security/guardrails-service/pkg/drift"
	"github.com/akto-api-security/guardrails-service/pkg/validator"
	"go.uber.org/zap"
)

type traceStateRecorder interface {
	Record(context.Context, int, string, drift.TraceEvent, time.Time) (drift.UpdateStatus, error)
}

type toolGate interface {
	Decide(context.Context, int, string, drift.TraceEvent, drift.PolicyGroup) drift.Decision
}

type traceAuditor interface {
	Submit(int, string, drift.TraceEvent, []string, func(string, string)) string
}

// observeEndpointHook returns the check the answer must wait on, or nil.
func (h *ValidationHandler) observeEndpointHook(ctx context.Context, account int, req *models.ValidateRequestParams, response string, responseSide bool) *driftCheck {
	if !h.rogueAgentsOn() {
		return nil
	}

	start := time.Now()
	sessionID, events, transcript, err := drift.ParseTranscript(req.Tag, req.RequestHeaders, req.Metadata, req.RequestPayload, response, req.Time, responseSide)
	if !transcript {
		var event drift.TraceEvent
		sessionID, event, err = drift.ParseEndpointHook(req.Tag, req.RequestHeaders, req.RequestPayload, response, req.Time, responseSide)
		if event.Kind != "" {
			events = []drift.TraceEvent{event}
		}
	}
	if err != nil {
		h.logger.Warn("drift_hook_unreadable", zap.Int("account", account), zap.String("status", err.Error()))
		return nil
	}
	request := hookRequest{headers: req.RequestHeaders, tag: req.Tag, payload: req.RequestPayload, ip: req.IP, path: req.Path, method: req.Method}
	var check *driftCheck
	for _, event := range events {
		// At most one event of a request is a call to be judged.
		if waiting := h.recordEndpointHook(ctx, account, sessionID, event, request, start); waiting != nil {
			check = waiting
		}
	}
	return check
}

// rogueAgentsOn is the only switch: with no policy asking for detection, hooks are not even read.
func (h *ValidationHandler) rogueAgentsOn() bool {
	return h.rogueAgentOn != nil && h.rogueAgentOn()
}

// recordEndpointHook stores a hook event and acts on it. It returns the verdict the answer waits on.
func (h *ValidationHandler) recordEndpointHook(ctx context.Context, account int, sessionID string, event drift.TraceEvent,
	request hookRequest, start time.Time) *driftCheck {
	unstored, stored := correlation(sessionID, event), ""
	if unstored == "" {
		stored = h.recordTraceState(ctx, account, sessionID, event, start)
		// A retried call is checked again, and gets the verdict it got the first time.
		if stored != string(drift.UpdateApplied) && stored != string(drift.UpdateDuplicate) {
			unstored = "state_" + stored
		}
	}
	if h.pathSkipped != nil && h.pathSkipped(request.headers, request.path) {
		return nil
	}
	switch event.Kind {
	case drift.ToolProposed:
		// The Compliance API reports calls that already ran, so only the end-of-turn audit applies.
		if event.Source == drift.SourceClaudeCompliance {
			return nil
		}
		return h.guardCall(account, sessionID, event, unstored, request, start)
	case drift.PromptSubmitted, drift.TraceStopped:
		if stored == string(drift.UpdateApplied) {
			h.turnBoundary(account, sessionID, event, request)
		}
	}
	return nil
}

// correlation names the id an event lacks to be tied to its turn, or "".
func correlation(sessionID string, event drift.TraceEvent) string {
	switch {
	case sessionID == "":
		return "session_unavailable"
	case event.PromptID == "":
		return "prompt_id_unavailable"
	}
	return ""
}

// guardCall judges a proposed call, or counts it as unchecked when it cannot be judged.
func (h *ValidationHandler) guardCall(account int, sessionID string, event drift.TraceEvent, unstored string,
	request hookRequest, start time.Time) *driftCheck {
	if h.rogueAgentPolicy == nil {
		return nil
	}
	policy, groups := h.rogueAgentPolicy(request.headers, request.tag, validator.RogueAgentCall)
	switch {
	case policy == "policy_out_of_scope" || policy == "policy_disabled":
		return nil
	case policy != "enabled":
		h.skipUnchecked(account, "", policy)
		return nil
	}
	if h.intentGate == nil {
		unstored = "unconfigured"
	}
	if unstored != "" {
		for _, group := range groups {
			h.skipUnchecked(account, group.Name, unstored)
		}
		return nil
	}
	return h.checkProposal(account, sessionID, event, groups, request, start)
}

// turnBoundary saves the prompt or reply, and audits the turn that just ended.
func (h *ValidationHandler) turnBoundary(account int, sessionID string, event drift.TraceEvent, request hookRequest) {
	if h.rogueAgentPolicy == nil {
		return
	}
	if policy, _ := h.rogueAgentPolicy(request.headers, request.tag, validator.RogueAgentCapture); policy == "enabled" && h.taskCapture != nil {
		h.taskCapture.Submit(account, sessionID, event)
	}
	if h.traceAuditor == nil {
		return
	}
	if policy, groups := h.rogueAgentPolicy(request.headers, request.tag, validator.RogueAgentTurnEnd); policy == "enabled" {
		h.traceAuditor.Submit(account, sessionID, event, mergedInstructions(groups),
			h.auditReporter(account, sessionID, event.Source, groups, request))
	}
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
