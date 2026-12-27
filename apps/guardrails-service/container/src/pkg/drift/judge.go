package drift

import (
	"context"
	"time"
)

const (
	judgeTimeout       = 950 * time.Millisecond
	judgeConcurrency   = 16
	judgeRatePerMinute = 600
	maxJudgeHistory    = 8
	// The existing request plus up to 16 KiB of conversation text at up to
	// six encoded bytes per byte, with room for the earlier tool facts.
	maxJudgeRequestBytes = 172 * 1024
)

type judgeAction struct {
	Kind        EventKind `json:"kind"`
	Tool        string    `json:"tool,omitempty"`
	MCPServer   string    `json:"mcpServer,omitempty"`
	IsMCP       bool      `json:"isMcp,omitempty"`
	Operation   Operation `json:"operation"`
	TargetClass string    `json:"targetClass,omitempty"`
	Outcome     Outcome   `json:"outcome"`
	Signals     []string  `json:"signals,omitempty"`
}

func projectJudgeAction(action ActionRecord) judgeAction {
	return judgeAction{
		Kind: action.Kind, Tool: action.Tool, MCPServer: action.MCPServer, IsMCP: action.IsMCP,
		Operation: action.Operation, TargetClass: action.TargetClass, Outcome: action.Outcome, Signals: action.Signals,
	}
}

type judgeInput struct {
	Account              int           `json:"account_id"`
	Mode                 string        `json:"mode"`
	Task                 string        `json:"task"`
	PromptTruncated      bool          `json:"task_truncated"`
	HistoryIncomplete    bool          `json:"history_incomplete"`
	PriorDenial          bool          `json:"prior_denial"`
	Actions              []judgeAction `json:"actions"`
	PolicyInstructions   []string      `json:"policy_instructions,omitempty"`
	PriorTurns           []judgeTurn   `json:"prior_turns,omitempty"`
	PriorTurnsIncomplete bool          `json:"prior_turns_incomplete,omitempty"`
	AssistantReply       *judgeText    `json:"assistant_reply,omitempty"`
}

type judgeResult struct {
	Verdict string `json:"verdict"`
	Outcome string `json:"outcome"`
}

// RealtimeJudge asks the model about one proposal. There is no work queue: IntentGate.Decide skips a
// check that finds no free slot.
type RealtimeJudge struct {
	slots chan struct{}
	admit func(context.Context, int) (bool, error)
	model func(context.Context, judgeInput) judgeResult
}

func NewRealtimeJudge(cards *RedisTasks, scannerURL, token string) *RealtimeJudge {
	if cards == nil {
		return nil
	}
	return &RealtimeJudge{
		slots: make(chan struct{}, judgeConcurrency),
		admit: cards.admitJudge, model: newJudgeModel(scannerURL, token),
	}
}

func (j *RealtimeJudge) evaluate(ctx context.Context, input judgeInput) judgeResult {
	if ctx.Err() != nil {
		return unavailableJudge(driftJobFailure(ctx, "unavailable"))
	}
	allowed, err := j.admit(ctx, input.Account)
	switch {
	case ctx.Err() != nil:
		return unavailableJudge(driftJobFailure(ctx, "unavailable"))
	case err != nil:
		return unavailableJudge("rate_store_error")
	case !allowed:
		return unavailableJudge("rate_limited")
	}
	result := j.model(ctx, input)
	if ctx.Err() != nil {
		return unavailableJudge(driftJobFailure(ctx, "unavailable"))
	}
	return result
}

func unavailableJudge(outcome string) judgeResult {
	return judgeResult{Verdict: "unavailable", Outcome: outcome}
}
