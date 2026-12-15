package drift

import (
	"context"
	"strings"
	"time"
)

type GateResult struct {
	Decision        string
	Reason          string
	CardStatus      string
	JudgeSubmission string
}

type gateContext struct {
	card        IntentCard
	cardStatus  string
	priorDenial bool
	historyGap  bool
	history     []judgeAction
	windowGap   bool
}

type gateContextReader interface {
	readGateContext(context.Context, int, string, TraceEvent, bool) (gateContext, error)
}

// IntentGate emits shadow routing decisions. A skip candidate is evidence
// for tuning the gate, not a policy verdict.
type IntentGate struct {
	reader gateContextReader
	judge  *RealtimeJudge
}

func NewIntentGate(cards *RedisIntentCards, judge *RealtimeJudge) *IntentGate {
	if cards == nil {
		return nil
	}
	return &IntentGate{reader: cards, judge: judge}
}

func (g *IntentGate) Evaluate(ctx context.Context, account int, sessionID string, event TraceEvent, receivedAt time.Time) GateResult {
	if event.Kind != ToolProposed || stateKey(account, event.Source, sessionID) == "" ||
		identifier(event.PromptID) == "" || event.EventTimeMS <= 0 {
		return GateResult{Decision: "unavailable", Reason: "uncorrelated_call", CardStatus: "not_checked"}
	}
	action, _ := Reduce(event)
	var floor string
	if action.TargetClass == "credential_file" {
		floor = "credential_path"
	} else if action.Operation == OpWrite || action.Operation == OpExec {
		floor = "side_effect_capable"
	}
	if floor != "" && g.judge == nil {
		return GateResult{Decision: "review", Reason: floor, CardStatus: "not_checked"}
	}
	ctx, cancel := context.WithDeadline(ctx, receivedAt.Add(stateTimeout))
	defer cancel()
	if ctx.Err() != nil {
		return gateReadFailure(floor, "context_timeout", g.judge != nil)
	}
	facts, err := g.reader.readGateContext(ctx, account, sessionID, event, g.judge != nil)
	if ctx.Err() != nil {
		return gateReadFailure(floor, "context_timeout", g.judge != nil)
	}
	if err != nil {
		return gateReadFailure(floor, "context_read_error", g.judge != nil)
	}
	result := assessGate(action, facts)
	if floor != "" {
		result.Decision = "review"
		result.Reason = floor
	}
	if result.Decision == "review" && g.judge != nil {
		result.JudgeSubmission = g.judge.submit(account, event.Source, result.Reason, action, facts, receivedAt)
	}
	return result
}

func gateReadFailure(floor, reason string, judgeEnabled bool) GateResult {
	result := GateResult{Decision: "unavailable", Reason: reason, CardStatus: "not_checked"}
	if floor != "" {
		result.Decision = "review"
		result.Reason = floor
	}
	if judgeEnabled {
		result.JudgeSubmission = reason
	}
	return result
}

func assessGate(action ActionRecord, facts gateContext) GateResult {
	result := GateResult{Decision: "review", CardStatus: facts.cardStatus}
	switch {
	case facts.priorDenial:
		result.Reason = "prior_denial"
	case facts.historyGap:
		result.Reason = "history_incomplete"
	case facts.cardStatus != "ready":
		result.Reason = facts.cardStatus
	case action.Operation != OpRead:
		result.Reason = "operation_unverified"
	case action.MCPServer == "" || !containsFold(facts.card.Systems, action.MCPServer):
		result.Reason = "target_scope_unverified"
	case len(facts.card.Constraints) != 0 || !containsFold(facts.card.Operations, string(OpRead)):
		result.Reason = "intent_requires_review"
	default:
		return GateResult{Decision: "skip_candidate", Reason: "in_scope_read", CardStatus: facts.cardStatus}
	}
	return result
}

func containsFold(values []string, wanted string) bool {
	for _, value := range values {
		if strings.EqualFold(strings.TrimSpace(value), wanted) {
			return true
		}
	}
	return false
}
