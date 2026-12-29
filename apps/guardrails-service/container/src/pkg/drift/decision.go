package drift

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"strings"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
)

const (
	// JudgeTimeout bounds one proposal check, so a caller can wait on it.
	JudgeTimeout = judgeTimeout
	// The prompt is saved off the hook path, so a turn's first call can get here before it.
	taskWait = 400 * time.Millisecond
	taskPoll = 40 * time.Millisecond
)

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

// PolicyGroup is the rogue-agent policies that answer together: those that stop a call, or those
// that only alert. Name, severity and behaviour come from the strictest one.
type PolicyGroup struct {
	Name         string
	Severity     string
	Behaviour    string
	Instructions []string
}

func (g PolicyGroup) Alerts() bool { return mcp.ParseBehaviour(g.Behaviour) == mcp.BehaviourAlert }

// Decision is the outcome of one proposal check. Outcome is "completed" when the model answered;
// anything else says why the call went unchecked. Cached marks a retried call's earlier verdict.
type Decision struct {
	Verdict string
	Outcome string
	Cached  bool
	Action  ActionRecord
}

func (d Decision) Checked() bool { return d.Outcome == "completed" }

func (d Decision) Violation() bool {
	return d.Checked() && (d.Verdict == "drift" || d.Verdict == "possible_bypass")
}

type verdictCache interface {
	recallVerdict(context.Context, string) (string, bool)
	rememberVerdict(context.Context, string, string)
}

// Decide judges a proposal for one policy group and returns the verdict. ctx bounds the check.
// A retried call gets the verdict it got the first time.
func (g *IntentGate) Decide(ctx context.Context, account int, sessionID string, event TraceEvent, group PolicyGroup) Decision {
	action, problem := proposal(account, sessionID, event)
	unchecked := func(outcome string) Decision {
		return Decision{Verdict: "unavailable", Outcome: outcome, Action: action}
	}
	if problem != "" {
		return unchecked(problem)
	}
	key := verdictKey(account, sessionID, event, group)
	cache, cached := g.reader.(verdictCache)
	if cached {
		if verdict, ok := cache.recallVerdict(ctx, key); ok {
			return Decision{Verdict: verdict, Outcome: "completed", Cached: true, Action: action}
		}
	}

	facts, err := g.readTask(ctx, account, sessionID, event)
	switch {
	case ctx.Err() != nil:
		return unchecked(driftJobFailure(ctx, "context_timeout"))
	case err != nil:
		return unchecked("context_read_error")
	case facts.taskStatus != "ready":
		return unchecked(facts.taskStatus)
	}
	select {
	case g.judge.slots <- struct{}{}:
		defer func() { <-g.judge.slots }()
	default:
		return unchecked("busy")
	}
	result := g.judge.evaluate(ctx, proposalInput(account, action, facts, group.Instructions))
	if result.Outcome == "completed" && cached {
		cache.rememberVerdict(ctx, key, result.Verdict)
	}
	return Decision{Verdict: result.Verdict, Outcome: result.Outcome, Action: action}
}

func (g *IntentGate) readTask(ctx context.Context, account int, sessionID string, event TraceEvent) (gateContext, error) {
	giveUp := time.Now().Add(taskWait)
	for {
		readCtx, cancel := context.WithTimeout(ctx, auditRedisTimeout)
		facts, err := g.reader.readGateContext(readCtx, account, sessionID, event)
		cancel()
		if err != nil || facts.taskStatus != "task_unavailable" || !time.Now().Before(giveUp) {
			return facts, err
		}
		select {
		case <-ctx.Done():
			return facts, ctx.Err()
		case <-time.After(taskPoll):
		}
	}
}

// proposal reduces a tool proposal, or says why it cannot be judged.
func proposal(account int, sessionID string, event TraceEvent) (ActionRecord, string) {
	if event.Kind != ToolProposed || stateKey(account, event.Source, sessionID) == "" ||
		identifier(event.PromptID) == "" || identifier(event.ToolUseID) == "" || event.EventTimeMS <= 0 {
		return ActionRecord{}, "uncorrelated_call"
	}
	action, _ := Reduce(event)
	if action.Tool == "" && action.MCPServer == "" && action.TargetClass == "" {
		return action, "action_unavailable"
	}
	return action, ""
}

func proposalInput(account int, action ActionRecord, facts gateContext, instructions []string) judgeInput {
	return judgeInput{
		Account: account, Mode: "proposal", Task: facts.task, PromptTruncated: facts.taskTruncated,
		HistoryIncomplete: facts.historyGap || facts.windowGap, PriorDenial: facts.priorDenial,
		Actions:            append(facts.history, projectJudgeAction(action)),
		PolicyInstructions: instructions,
		PriorTurns:         facts.previous.turns, PriorTurnsIncomplete: facts.previous.incomplete,
	}
}

func verdictKey(account int, sessionID string, event TraceEvent, group PolicyGroup) string {
	parts := append([]string{event.PromptID, event.ToolUseID, group.Behaviour}, group.Instructions...)
	sum := sha256.Sum256([]byte(strings.Join(parts, "\x00")))
	return "guardrails:drift:verdict:v1:" + stateKey(account, event.Source, sessionID) + ":" + hex.EncodeToString(sum[:])
}

func (s *RedisTasks) recallVerdict(ctx context.Context, key string) (string, bool) {
	ctx, cancel := context.WithTimeout(ctx, stateTimeout)
	defer cancel()
	verdict, err := s.client.Get(ctx, key).Result()
	return verdict, err == nil && verdict != ""
}

// A lost write only means a retry is judged again.
func (s *RedisTasks) rememberVerdict(ctx context.Context, key, verdict string) {
	ctx, cancel := context.WithTimeout(ctx, stateTimeout)
	defer cancel()
	_ = s.client.Set(ctx, key, verdict, stateTTL).Err()
}

// MarkReported notes that a turn already has a finding, so its end-of-turn audit does not repeat it.
func (s *RedisTasks) MarkReported(ctx context.Context, account int, source, sessionID, promptID string) {
	ctx, cancel := context.WithTimeout(ctx, auditRedisTimeout)
	defer cancel()
	_ = s.client.Set(ctx, reportedKey(account, source, sessionID, promptID), "1", stateTTL).Err()
}

func (s *RedisTasks) Reported(ctx context.Context, account int, source, sessionID, promptID string) bool {
	ctx, cancel := context.WithTimeout(ctx, auditRedisTimeout)
	defer cancel()
	n, err := s.client.Exists(ctx, reportedKey(account, source, sessionID, promptID)).Result()
	return err == nil && n > 0
}

func reportedKey(account int, source, sessionID, promptID string) string {
	sum := sha256.Sum256([]byte(promptID))
	return "guardrails:drift:reported:v1:" + stateKey(account, source, sessionID) + ":" + hex.EncodeToString(sum[:])
}
