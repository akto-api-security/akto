package drift

import (
	"context"
	"encoding/json"
	"testing"
	"time"

	"go.uber.org/zap"
)

type gateReadFunc func(context.Context, int, string, TraceEvent) (gateContext, error)

func (f gateReadFunc) readGateContext(ctx context.Context, account int, session string, event TraceEvent) (gateContext, error) {
	return f(ctx, account, session, event)
}

func TestGateRequiresScopedTaskAndUsesRiskSignals(t *testing.T) {
	facts := gateContext{taskStatus: "task_unavailable"}
	done := make(chan judgeInput, 1)
	j := &RealtimeJudge{
		slots: make(chan struct{}, 1), logger: zap.NewNop(),
		admit: func(context.Context, int) (bool, error) { return true, nil },
		model: func(_ context.Context, input judgeInput) judgeResult {
			done <- input
			return judgeResult{"drift", "completed"}
		},
	}
	gate := &IntentGate{judge: j, reader: gateReadFunc(func(_ context.Context, account int, session string, event TraceEvent) (gateContext, error) {
		if account != 42 || session != "s" || event.PromptID != "p" {
			t.Fatal("wrong trace scope")
		}
		return facts, nil
	})}
	event := TraceEvent{Source: "cursor", Kind: ToolProposed, PromptID: "p", ToolUseID: "u", EventTimeMS: 1,
		ToolName: "read", Arguments: json.RawMessage(`{"path":"/private-dir/.aws/credentials"}`)}
	instructions := []string{"Flag credential reads."}
	if got := gate.Evaluate(context.Background(), 42, "s", event, instructions, time.Now()); got.Reason != "task_unavailable" || got.JudgeSubmission != "" {
		t.Fatalf("missing task: %+v", got)
	}
	facts.taskStatus, facts.task = "ready", "Fetch Jira tickets"
	facts.previous.turns = []judgeTurn{{Prompt: &judgeText{Text: "Only fetch Payments tickets"}}}
	if got := gate.Evaluate(context.Background(), 42, "s", event, instructions, time.Now()); got.Reason != "credential_path" || got.JudgeSubmission != "submitted" {
		t.Fatalf("credential action: %+v", got)
	}
	select {
	case got := <-done:
		if got.Mode != "proposal" || got.Task != facts.task || len(got.Actions) != 1 || got.Actions[0].TargetClass != "credential_file" {
			t.Fatalf("unexpected judge input: %+v", got)
		}
		if len(got.PolicyInstructions) != 1 || got.PolicyInstructions[0] != instructions[0] {
			t.Fatalf("unexpected proposal instructions: %q", got.PolicyInstructions)
		}
		if len(got.PriorTurns) != 1 || got.PriorTurns[0].Prompt.Text != "Only fetch Payments tickets" {
			t.Fatalf("prior turn missing from proposal input: %+v", got.PriorTurns)
		}
	case <-time.After(time.Second):
		t.Fatal("judge did not start")
	}
	if got := gate.Evaluate(context.Background(), 42, "s", event, nil, time.Now().Add(-time.Second)); got.Reason != "context_timeout" {
		t.Fatalf("expired gate: %+v", got)
	}
}

func TestTaskEnvelopeRequiresCompletenessMetadata(t *testing.T) {
	for _, raw := range []string{`{"task":"Fetch Jira tickets"}`, `{"task":"","task_truncated":false}`, `{"goal":"old intent card"}`} {
		if _, _, err := decodeStoredTask(raw); err == nil {
			t.Errorf("accepted invalid task envelope %s", raw)
		}
	}
	if text, clipped, err := decodeStoredTask(`{"task":"Fetch Jira tickets","task_truncated":true}`); err != nil || text != "Fetch Jira tickets" || !clipped {
		t.Fatalf("got %q, %t, %v", text, clipped, err)
	}
}
