package drift

import (
	"context"
	"encoding/json"
	"errors"
	"testing"
	"time"
)

func TestGateCandidateRequiresGroundedRead(t *testing.T) {
	action := ActionRecord{Operation: OpRead, MCPServer: "jira"}
	facts := gateContext{cardStatus: "ready", card: IntentCard{Systems: []string{"Jira"}, Operations: []string{"read"}}}
	if result := assessGate(action, facts); result.Decision != "skip_candidate" {
		t.Fatalf("in-scope read candidate: %+v", result)
	}
	for _, tc := range []struct {
		reason string
		change func(*ActionRecord, *gateContext)
	}{
		{"prior_denial", func(_ *ActionRecord, f *gateContext) { f.priorDenial = true }},
		{"history_incomplete", func(_ *ActionRecord, f *gateContext) { f.historyGap = true }},
		{"prompt_truncated", func(_ *ActionRecord, f *gateContext) { f.cardStatus = "prompt_truncated" }},
		{"card_unavailable", func(_ *ActionRecord, f *gateContext) { f.cardStatus = "card_unavailable" }},
		{"operation_unverified", func(a *ActionRecord, _ *gateContext) { a.Operation = OpUnknown }},
		{"target_scope_unverified", func(a *ActionRecord, _ *gateContext) { a.MCPServer = "jira-archive" }},
		{"intent_requires_review", func(_ *ActionRecord, f *gateContext) { f.card.Constraints = []string{"Review before acting"} }},
	} {
		t.Run(tc.reason, func(t *testing.T) {
			a, f := action, facts
			tc.change(&a, &f)
			if got := assessGate(a, f); got.Decision != "review" || got.Reason != tc.reason {
				t.Fatalf("got %+v", got)
			}
		})
	}
}

func TestGateContextDistinguishesIncompleteAndInvalidCard(t *testing.T) {
	for _, tc := range []struct {
		raw    string
		status string
	}{
		{`{"prompt_truncated":false,"card":` + validIntent + `}`, "ready"},
		{`{"prompt_truncated":true,"card":` + validIntent + `}`, "prompt_truncated"},
		{`{"card":` + validIntent + `}`, ""},
		{validIntent, ""},
	} {
		facts, err := decodeGateContext([]any{"ready", tc.raw, int64(1), int64(0), "[]", int64(0)})
		if tc.status == "" {
			if err == nil {
				t.Fatal("card without completeness metadata was accepted")
			}
		} else if err != nil || facts.cardStatus != tc.status || !facts.priorDenial || facts.historyGap {
			t.Fatalf("got %+v, %v", facts, err)
		}
	}
}

type gateReadFunc func(context.Context, int, string, TraceEvent, bool) (gateContext, error)

func (f gateReadFunc) readGateContext(ctx context.Context, account int, session string, event TraceEvent, includeHistory bool) (gateContext, error) {
	return f(ctx, account, session, event, includeHistory)
}

func TestGateHonorsBudgetAndDoesNotReadForSensitivePath(t *testing.T) {
	reads := 0
	gate := &IntentGate{reader: gateReadFunc(func(context.Context, int, string, TraceEvent, bool) (gateContext, error) {
		reads++
		return gateContext{}, errors.New("Redis unavailable")
	})}
	event := TraceEvent{Kind: ToolProposed, Source: "cursor", PromptID: "p", EventTimeMS: 1, ToolName: "read",
		Arguments: json.RawMessage(`{"path":"~/.aws/credentials"}`)}
	ctx := context.Background()
	if got := gate.Evaluate(ctx, 42, "s", event, time.Now()); got.Reason != "credential_path" || reads != 0 {
		t.Fatalf("sensitive path: %+v, reads=%d", got, reads)
	}
	event.Arguments = nil
	if got := gate.Evaluate(ctx, 42, "s", event, time.Now().Add(-time.Second)); got.Reason != "context_timeout" || reads != 0 {
		t.Fatalf("expired budget: %+v, reads=%d", got, reads)
	}
	if got := gate.Evaluate(ctx, 42, "s", event, time.Now().Add(time.Second)); got.Reason != "context_read_error" || reads != 1 {
		t.Fatalf("read failure: %+v, reads=%d", got, reads)
	}
}
