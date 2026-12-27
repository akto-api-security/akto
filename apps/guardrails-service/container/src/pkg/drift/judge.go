package drift

import (
	"context"
	"time"

	"go.uber.org/zap"
)

const (
	judgeTimeout       = 950 * time.Millisecond
	judgeConcurrency   = 2
	judgeRatePerMinute = 60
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

// RealtimeJudge starts at proposal intake and publishes a shadow result.
// There is no work queue and the existing validation does not await it.
type RealtimeJudge struct {
	slots  chan struct{}
	logger *zap.Logger
	admit  func(context.Context, int) (bool, error)
	model  func(context.Context, judgeInput) judgeResult
}

func NewRealtimeJudge(cards *RedisTasks, scannerURL, token string, logger *zap.Logger) *RealtimeJudge {
	if cards == nil {
		return nil
	}
	return &RealtimeJudge{
		slots: make(chan struct{}, judgeConcurrency), logger: logger,
		admit: cards.admitJudge, model: newJudgeModel(scannerURL, token),
	}
}

func (j *RealtimeJudge) submit(account int, source, reason string, refs []zap.Field, action ActionRecord, facts gateContext, instructions []string, receivedAt time.Time) string {
	deadline := receivedAt.Add(judgeTimeout)
	if !time.Now().Before(deadline) {
		return "timeout"
	}
	select {
	case j.slots <- struct{}{}:
	default:
		return "busy"
	}
	input := judgeInput{
		Account: account, Mode: "proposal", Task: facts.task, PromptTruncated: facts.taskTruncated,
		HistoryIncomplete: facts.historyGap || facts.windowGap, PriorDenial: facts.priorDenial,
		Actions:            append(facts.history, projectJudgeAction(action)),
		PolicyInstructions: instructions,
		PriorTurns:         facts.previous.turns, PriorTurnsIncomplete: facts.previous.incomplete,
	}
	go func() {
		defer func() { <-j.slots }()
		ctx, cancel := context.WithDeadline(context.Background(), deadline)
		defer cancel()
		log := j.logger.With(zap.Int("account", account), zap.String("connector", source),
			zap.String("gate_reason", reason)).With(refs...)
		log.Info("drift_realtime_judge_started", zap.Int("prior_turns", len(input.PriorTurns)),
			zap.Bool("prior_turns_incomplete", input.PriorTurnsIncomplete))
		result := j.evaluate(ctx, input)
		log.Info("drift_realtime_judge_completed", zap.String("verdict", result.Verdict), zap.String("outcome", result.Outcome),
			zap.Duration("duration", time.Since(receivedAt)))
	}()
	return "submitted"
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
