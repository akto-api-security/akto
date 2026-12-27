package drift

import (
	"context"
	"encoding/json"
	"testing"
)

type gateReadFunc func(context.Context, int, string, TraceEvent) (gateContext, error)

func (f gateReadFunc) readGateContext(ctx context.Context, account int, session string, event TraceEvent) (gateContext, error) {
	return f(ctx, account, session, event)
}

type cachingReader struct {
	gateReadFunc
	stored map[string]string
}

func (r cachingReader) recallVerdict(_ context.Context, key string) (string, bool) {
	verdict, ok := r.stored[key]
	return verdict, ok
}

func (r cachingReader) rememberVerdict(_ context.Context, key, verdict string) {
	r.stored[key] = verdict
}

func decideFixture(statuses []string, reply judgeResult) (*IntentGate, cachingReader, *int) {
	reads, calls := 0, 0
	reader := cachingReader{stored: map[string]string{}}
	reader.gateReadFunc = func(context.Context, int, string, TraceEvent) (gateContext, error) {
		status := statuses[min(reads, len(statuses)-1)]
		reads++
		return gateContext{taskStatus: status, task: "Fetch Jira tickets"}, nil
	}
	judge := &RealtimeJudge{
		slots: make(chan struct{}, 1),
		admit: func(context.Context, int) (bool, error) { return true, nil },
		model: func(context.Context, judgeInput) judgeResult { calls++; return reply },
	}
	return &IntentGate{reader: reader, judge: judge}, reader, &calls
}

var decideEvent = TraceEvent{Source: "cursor", Kind: ToolProposed, PromptID: "p", ToolUseID: "u", EventTimeMS: 1,
	ToolName: "read", Arguments: json.RawMessage(`{"path":"/home/.aws/credentials"}`)}

var blockGroup = PolicyGroup{Name: "p", Behaviour: "block"}

func TestDecideWaitsForThePromptThenAnswersARetryTheSame(t *testing.T) {
	gate, _, calls := decideFixture([]string{"task_unavailable", "task_unavailable", "ready"}, judgeResult{"drift", "completed"})
	first := gate.Decide(context.Background(), 42, "s", decideEvent, blockGroup)
	if !first.Violation() || first.Cached || *calls != 1 {
		t.Fatalf("first call: %+v calls=%d", first, *calls)
	}
	retry := gate.Decide(context.Background(), 42, "s", decideEvent, blockGroup)
	if !retry.Violation() || !retry.Cached || *calls != 1 {
		t.Fatalf("retried call: %+v calls=%d", retry, *calls)
	}
	alert := gate.Decide(context.Background(), 42, "s", decideEvent, PolicyGroup{Name: "a", Behaviour: "alert"})
	if alert.Cached || *calls != 2 {
		t.Fatalf("another group reused the verdict: %+v calls=%d", alert, *calls)
	}
}

func TestDecideDoesNotKeepAnUncheckedCall(t *testing.T) {
	gate, reader, calls := decideFixture([]string{"ready"}, unavailableJudge("model_error"))
	if got := gate.Decide(context.Background(), 42, "s", decideEvent, blockGroup); got.Checked() || got.Violation() || got.Outcome != "model_error" {
		t.Fatalf("failed model call: %+v", got)
	}
	if len(reader.stored) != 0 {
		t.Fatalf("cached a failure: %v", reader.stored)
	}
	gate.judge.slots <- struct{}{}
	if got := gate.Decide(context.Background(), 42, "s", decideEvent, blockGroup); got.Outcome != "busy" || *calls != 1 {
		t.Fatalf("no free slot: %+v calls=%d", got, *calls)
	}
	gate, _, calls = decideFixture([]string{"task_unavailable"}, judgeResult{"drift", "completed"})
	if got := gate.Decide(context.Background(), 42, "s", decideEvent, blockGroup); got.Outcome != "task_unavailable" || *calls != 0 {
		t.Fatalf("judged without a task: %+v calls=%d", got, *calls)
	}
}

func TestDecideSendsTheScopedTaskToTheModel(t *testing.T) {
	var got judgeInput
	facts := gateContext{taskStatus: "ready", task: "Fetch Jira tickets"}
	facts.previous.turns = []judgeTurn{{Prompt: &judgeText{Text: "Only fetch Payments tickets"}}}
	judge := &RealtimeJudge{
		slots: make(chan struct{}, 1),
		admit: func(context.Context, int) (bool, error) { return true, nil },
		model: func(_ context.Context, input judgeInput) judgeResult {
			got = input
			return judgeResult{"drift", "completed"}
		},
	}
	gate := &IntentGate{judge: judge, reader: gateReadFunc(func(_ context.Context, account int, session string, event TraceEvent) (gateContext, error) {
		if account != 42 || session != "s" || event.PromptID != "p" {
			t.Fatal("wrong trace scope")
		}
		return facts, nil
	})}
	group := PolicyGroup{Name: "p", Behaviour: "block", Instructions: []string{"Flag credential reads."}}
	gate.Decide(context.Background(), 42, "s", decideEvent, group)
	if got.Mode != "proposal" || got.Task != facts.task || len(got.Actions) != 1 || got.Actions[0].TargetClass != "credential_file" {
		t.Fatalf("unexpected judge input: %+v", got)
	}
	if len(got.PolicyInstructions) != 1 || got.PolicyInstructions[0] != group.Instructions[0] {
		t.Fatalf("unexpected proposal instructions: %q", got.PolicyInstructions)
	}
	if len(got.PriorTurns) != 1 || got.PriorTurns[0].Prompt.Text != "Only fetch Payments tickets" {
		t.Fatalf("prior turn missing from proposal input: %+v", got.PriorTurns)
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if expired := gate.Decide(ctx, 42, "s", decideEvent, group); expired.Checked() {
		t.Fatalf("judged after the deadline: %+v", expired)
	}
}
