package drift

import (
	"context"
	"strings"
	"time"

	"go.uber.org/zap"
)

const (
	auditConcurrency   = 4
	auditRatePerMinute = 12
	auditSettleTime    = 3 * time.Second
	auditTimeout       = 12 * time.Second
)

func projectAuditInput(trace TraceState, boundary auditBoundary) judgeInput {
	input := judgeInput{Mode: "trace", HistoryIncomplete: trace.Truncated}
	type callState struct {
		proposal bool
		outcome  bool
	}
	calls := make(map[string]callState)
	for _, action := range trace.Actions {
		if action.EventTimeMS < trace.AnchorAtMS || action.EventTimeMS > boundary.atMS ||
			(action.EventTimeMS == boundary.atMS && boundary.kind == PromptSubmitted) ||
			identifier(action.ToolUseID) == "" {
			input.HistoryIncomplete = true
			continue
		}
		call := calls[action.ToolUseID]
		call.proposal = call.proposal || action.Kind == ToolProposed
		call.outcome = call.outcome || (action.Kind != ToolProposed && action.Outcome != OutcomeUnknown)
		calls[action.ToolUseID] = call
		input.Actions = append(input.Actions, projectJudgeAction(action))
		input.PriorDenial = input.PriorDenial || action.Outcome == OutcomeDenied
	}
	for _, call := range calls {
		input.HistoryIncomplete = input.HistoryIncomplete || !call.proposal || !call.outcome
	}
	return input
}

type auditStore interface {
	load(context.Context, string, auditBoundary) (judgeInput, string, string)
	claim(context.Context, int, string, string) string
}

// TraceAuditor runs a bounded audit for an ended turn.
type TraceAuditor struct {
	store  auditStore
	slots  chan struct{}
	logger *zap.Logger
	model  func(context.Context, judgeInput) judgeResult
}

func NewTraceAuditor(cards *RedisTasks, scannerURL, token string, logger *zap.Logger) *TraceAuditor {
	if cards == nil {
		return nil
	}
	return &TraceAuditor{
		store: redisAuditStore{client: cards.client}, slots: make(chan struct{}, auditConcurrency),
		logger: logger, model: newJudgeModel(scannerURL, token),
	}
}

// Submit audits an ended turn. onViolation, when set, receives the audited turn's prompt id and the
// verdict if the audit found drift or a bypass.
func (a *TraceAuditor) Submit(account int, sessionID string, event TraceEvent, instructions []string, onViolation func(promptID, verdict string)) string {
	key := stateKey(account, event.Source, sessionID)
	if key == "" || identifier(event.PromptID) == "" || event.EventTimeMS <= 0 ||
		(event.Kind != TraceStopped && event.Kind != PromptSubmitted) {
		return "invalid_boundary"
	}
	select {
	case a.slots <- struct{}{}:
	default:
		a.logger.Warn("drift_audit_skipped", zap.Int("account", account), zap.String("outcome", "busy"))
		return "busy"
	}
	boundary := auditBoundary{kind: event.Kind, source: event.Source, promptID: event.PromptID, atMS: event.EventTimeMS}
	started := time.Now()
	go func() {
		defer func() { <-a.slots }()
		ctx, cancel := context.WithDeadline(context.Background(), started.Add(auditTimeout))
		defer cancel()
		log := a.logger.With(zap.Int("account", account), zap.String("connector", boundary.source),
			zap.String("boundary", string(boundary.kind))).With(LogRefs(account, sessionID, event)...)
		log.Info("drift_audit_started")
		timer := time.NewTimer(auditSettleTime)
		defer timer.Stop()
		result, anchor := unavailableJudge("timeout"), ""
		select {
		case <-timer.C:
			result, anchor = a.evaluate(ctx, account, key, boundary, instructions)
		case <-ctx.Done():
		}
		log.Info("drift_audit_completed", zap.String("verdict", result.Verdict), zap.String("outcome", result.Outcome),
			zap.Duration("duration", time.Since(started)))
		if onViolation != nil && (Decision{Verdict: result.Verdict, Outcome: result.Outcome}).Violation() {
			// The anchor is "promptID:milliseconds"; prompt ids may hold colons themselves.
			if i := strings.LastIndexByte(anchor, ':'); i > 0 {
				onViolation(anchor[:i], result.Verdict)
			}
		}
	}()
	return "submitted"
}

func (a *TraceAuditor) evaluate(ctx context.Context, account int, key string, boundary auditBoundary, instructions []string) (judgeResult, string) {
	if ctx.Err() != nil {
		return unavailableJudge(driftJobFailure(ctx, "unavailable")), ""
	}
	input, anchor, status := a.store.load(ctx, key, boundary)
	if ctx.Err() != nil || status != "ready" {
		return unavailableJudge(driftJobFailure(ctx, status)), anchor
	}
	if status := a.store.claim(ctx, account, key, anchor); ctx.Err() != nil || status != "claimed" {
		return unavailableJudge(driftJobFailure(ctx, status)), anchor
	}
	input.Account = account
	input.PolicyInstructions = instructions
	result := a.model(ctx, input)
	if ctx.Err() != nil {
		return unavailableJudge(driftJobFailure(ctx, "unavailable")), anchor
	}
	return result, anchor
}
