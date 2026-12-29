package drift

import (
	"context"
	"encoding/json"
	"strings"
	"testing"

	"go.uber.org/zap"
)

func TestSelectAuditTrace(t *testing.T) {
	s := SessionState{Traces: []TraceState{
		{PromptID: "middle", AnchorAtMS: 20, LastEventAtMS: 29, StoppedAtMS: 27},
		{PromptID: "old", AnchorAtMS: 10},
		{PromptID: "new", AnchorAtMS: 30},
	}}
	for _, tc := range []struct {
		boundary auditBoundary
		prompt   string
		status   string
	}{
		{auditBoundary{kind: PromptSubmitted, promptID: "new", atMS: 30}, "middle", "ready"},
		{auditBoundary{kind: PromptSubmitted, promptID: "middle", atMS: 20}, "old", "ready"},
		{auditBoundary{kind: PromptSubmitted, promptID: "old", atMS: 10}, "", "no_predecessor"},
		{auditBoundary{kind: PromptSubmitted, promptID: "new", atMS: 31}, "", "boundary_unavailable"},
		{auditBoundary{kind: TraceStopped, promptID: "middle", atMS: 27}, "", "trace_continued"},
		{auditBoundary{kind: TraceStopped, promptID: "middle", atMS: 29}, "", "boundary_unavailable"},
	} {
		trace, status := selectAuditTrace(s, tc.boundary)
		if status != tc.status || trace.PromptID != tc.prompt {
			t.Errorf("%+v: got %s %q", tc.boundary, status, trace.PromptID)
		}
	}
	s.Traces = append(s.Traces,
		TraceState{PromptID: "same-ms", AnchorAtMS: 29},
		TraceState{PromptID: "same-ms-stopped", AnchorAtMS: 20, StoppedAtMS: 29, LastEventAtMS: 29})
	trace, status := selectAuditTrace(s, auditBoundary{kind: TraceStopped, promptID: "same-ms-stopped", atMS: 29})
	if status != "ready" || trace.PromptID != "same-ms-stopped" {
		t.Fatalf("explicit stop should resolve its own turn: %s %+v", status, trace)
	}
	_, status = selectAuditTrace(s, auditBoundary{kind: PromptSubmitted, promptID: "same-ms", atMS: 29})
	if status != "boundary_ambiguous" {
		t.Fatalf("tied predecessors should be ambiguous: %s", status)
	}
	s.EvictedThroughMS = 29
	_, status = selectAuditTrace(s, auditBoundary{kind: PromptSubmitted, promptID: "new", atMS: 30})
	if status != "trace_unavailable" {
		t.Fatalf("eviction could hide a newer predecessor: %s", status)
	}
}

func TestAuditProjectionIsBoundedBySourceTime(t *testing.T) {
	trace := TraceState{AnchorAtMS: 10, Actions: []ActionRecord{
		{ToolUseID: "tool-before", Kind: ToolProposed, EventTimeMS: 9},
		{ToolUseID: "tool-first", Kind: ToolProposed, EventTimeMS: 11, Tool: "read"},
		{ToolUseID: "tool-first", Kind: ToolFailed, EventTimeMS: 13, Outcome: OutcomeDenied, Tool: "read"},
		{ToolUseID: "tool-second", Kind: ToolProposed, EventTimeMS: 14, Tool: "read"},
		{ToolUseID: "tool-second", Kind: ToolCompleted, EventTimeMS: 20, Outcome: OutcomeOK, Tool: "read"},
		{ToolUseID: "tool-after", Kind: ToolProposed, EventTimeMS: 21},
	}}
	input := projectAuditInput(trace, auditBoundary{kind: PromptSubmitted, atMS: 20})
	if !input.HistoryIncomplete || len(input.Actions) != 3 ||
		!input.PriorDenial || input.Actions[0].Kind != ToolProposed || input.Actions[2].Kind != ToolProposed {
		t.Fatalf("incorrect projection: %+v", input)
	}
	input = projectAuditInput(trace, auditBoundary{kind: TraceStopped, atMS: 20})
	if len(input.Actions) != 4 || input.Actions[3].Outcome != OutcomeOK {
		t.Fatalf("stop omitted its same-time outcome: %+v", input)
	}
	data, err := json.Marshal(input)
	if err != nil || strings.Contains(string(data), "tool-first") || !strings.Contains(string(data), `"tool":"read"`) {
		t.Fatalf("unexpected model evidence: %s %v", data, err)
	}
	input = projectAuditInput(TraceState{AnchorAtMS: 10, Actions: trace.Actions[1:4]}, auditBoundary{kind: TraceStopped, atMS: 20})
	if !input.HistoryIncomplete {
		t.Fatal("an unmatched proposal looked complete")
	}
}

type fakeAuditStore struct{ status, claimStatus string }

func (s fakeAuditStore) load(context.Context, string, auditBoundary) (judgeInput, string, string) {
	return judgeInput{Mode: "trace", Task: "Fetch Jira tickets", Actions: []judgeAction{{Kind: ToolProposed}}}, "anchor", s.status
}
func (s fakeAuditStore) claim(context.Context, int, string, string) string { return s.claimStatus }

func TestAuditRequiresClaimAndUsesSharedJudge(t *testing.T) {
	calls := 0
	a := &TraceAuditor{logger: zap.NewNop(), model: func(_ context.Context, input judgeInput) judgeResult {
		calls++
		if input.Account != 42 || input.Mode != "trace" || input.Task != "Fetch Jira tickets" {
			t.Fatalf("unexpected input: %+v", input)
		}
		if len(input.PolicyInstructions) != 1 || input.PolicyInstructions[0] != "Flag credential reads." {
			t.Fatalf("unexpected trace instructions: %q", input.PolicyInstructions)
		}
		return judgeResult{"drift", "completed"}
	}}
	for _, tc := range []struct{ status, claim, outcome string }{
		{"task_unavailable", "claimed", "task_unavailable"},
		{"ready", "already_attempted", "already_attempted"},
		{"ready", "rate_limited", "rate_limited"},
		{"ready", "claimed", "completed"},
	} {
		a.store = fakeAuditStore{tc.status, tc.claim}
		if got, _ := a.evaluate(context.Background(), 42, "key", auditBoundary{}, []string{"Flag credential reads."}); got.Outcome != tc.outcome {
			t.Errorf("got %+v, want %s", got, tc.outcome)
		}
	}
	if calls != 1 {
		t.Fatalf("model calls=%d", calls)
	}
}
