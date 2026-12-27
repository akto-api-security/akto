package drift

import (
	"context"
	"time"
)

type GateResult struct {
	Decision        string
	Reason          string
	TaskStatus      string
	JudgeSubmission string
}

type gateContext struct {
	task          string
	taskStatus    string
	taskTruncated bool
	priorDenial   bool
	historyGap    bool
	history       []judgeAction
	windowGap     bool
	previous      turnHistory
}

type gateContextReader interface {
	readGateContext(context.Context, int, string, TraceEvent) (gateContext, error)
}

// IntentGate routes correlated proposals and adds deterministic risk signals.
// Scope relative to the task is evaluated by agent-guard.
type IntentGate struct {
	reader gateContextReader
	judge  *RealtimeJudge
}

func NewIntentGate(tasks *RedisTasks, judge *RealtimeJudge) *IntentGate {
	if tasks == nil || judge == nil {
		return nil
	}
	return &IntentGate{reader: tasks, judge: judge}
}

func (g *IntentGate) Evaluate(ctx context.Context, account int, sessionID string, event TraceEvent, instructions []string, receivedAt time.Time) GateResult {
	if event.Kind != ToolProposed || stateKey(account, event.Source, sessionID) == "" ||
		identifier(event.PromptID) == "" || identifier(event.ToolUseID) == "" || event.EventTimeMS <= 0 {
		return GateResult{Decision: "unavailable", Reason: "uncorrelated_call", TaskStatus: "not_checked"}
	}
	action, _ := Reduce(event)
	if action.Tool == "" && action.MCPServer == "" && action.TargetClass == "" {
		return GateResult{Decision: "unavailable", Reason: "action_unavailable", TaskStatus: "not_checked"}
	}
	ctx, cancel := context.WithDeadline(ctx, receivedAt.Add(stateTimeout))
	defer cancel()
	if ctx.Err() != nil {
		return GateResult{Decision: "unavailable", Reason: "context_timeout", TaskStatus: "not_checked"}
	}
	facts, err := g.reader.readGateContext(ctx, account, sessionID, event)
	if ctx.Err() != nil {
		return GateResult{Decision: "unavailable", Reason: "context_timeout", TaskStatus: "not_checked"}
	}
	if err != nil {
		return GateResult{Decision: "unavailable", Reason: "context_read_error", TaskStatus: "not_checked"}
	}
	if facts.taskStatus != "ready" {
		return GateResult{Decision: "unavailable", Reason: facts.taskStatus, TaskStatus: facts.taskStatus}
	}
	reason := "task_scope_review"
	switch {
	case action.TargetClass == "credential_file":
		reason = "credential_path"
	case facts.priorDenial:
		reason = "prior_denial"
	case action.Operation == OpWrite || action.Operation == OpExec:
		reason = "side_effect_capable"
	case facts.taskTruncated || facts.historyGap || facts.windowGap:
		reason = "partial_evidence"
	case action.Operation == OpUnknown:
		reason = "operation_unverified"
	}
	return GateResult{Decision: "review", Reason: reason, TaskStatus: facts.taskStatus,
		JudgeSubmission: g.judge.submit(account, event.Source, reason, LogRefs(account, sessionID, event), action, facts, instructions, receivedAt)}
}
