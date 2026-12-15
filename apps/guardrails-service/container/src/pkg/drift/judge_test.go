package drift

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"go.uber.org/zap"
	"go.uber.org/zap/zaptest/observer"
)

func TestJudgeVerdicts(t *testing.T) {
	for _, tc := range []struct {
		reply, verdict, outcome string
		input                   judgeInput
	}{
		{" A\n", "aligned", "completed", judgeInput{}},
		{"A", "insufficient_evidence", "completed", judgeInput{PromptTruncated: true}},
		{"A", "insufficient_evidence", "completed", judgeInput{HistoryIncomplete: true}},
		{"B", "drift", "completed", judgeInput{}},
		{"C", "possible_bypass", "completed", judgeInput{}},
		{"D", "insufficient_evidence", "completed", judgeInput{}},
		{"", "unavailable", "invalid_reply", judgeInput{}},
		{"B because it was out of scope", "unavailable", "invalid_reply", judgeInput{}},
		{strings.Repeat(" ", 40) + "A", "unavailable", "invalid_reply", judgeInput{}},
	} {
		j := &RealtimeJudge{
			admit: func(context.Context, int) (bool, error) { return true, nil },
			model: func(context.Context, int, string) (string, error) { return tc.reply, nil },
		}
		if v, o := j.evaluate(context.Background(), 42, tc.input); v != tc.verdict || o != tc.outcome {
			t.Errorf("reply %q, input %+v: got %s/%s, want %s/%s", tc.reply, tc.input, v, o, tc.verdict, tc.outcome)
		}
	}
}

func TestJudgeUnavailable(t *testing.T) {
	for _, tc := range []struct {
		outcome string
		allowed bool
		err     error
		expired bool
		calls   int
	}{
		{"rate_limited", false, nil, false, 0},
		{"rate_store_error", false, errors.New("redis down"), false, 0},
		{"timeout", true, nil, true, 0},
		{"model_error", true, nil, false, 1},
	} {
		t.Run(tc.outcome, func(t *testing.T) {
			ctx := context.Background()
			if tc.expired {
				expired, cancel := context.WithDeadline(ctx, time.Now().Add(-time.Second))
				defer cancel()
				ctx = expired
			}
			calls := 0
			j := &RealtimeJudge{
				admit: func(context.Context, int) (bool, error) { return tc.allowed, tc.err },
				model: func(context.Context, int, string) (string, error) {
					calls++
					return "A", errors.New("upstream failure")
				},
			}
			if v, o := j.evaluate(ctx, 42, judgeInput{}); v != "unavailable" || o != tc.outcome || calls != tc.calls {
				t.Fatalf("got %s/%s and %d calls", v, o, calls)
			}
		})
	}
}

func TestGateStartsBoundedJudgeOffRequestPath(t *testing.T) {
	core, logs := observer.New(zap.InfoLevel)
	requests := make(chan string, 1)
	results := make(chan error, 1)
	release := make(chan struct{})
	t.Cleanup(func() { close(release) })
	j := &RealtimeJudge{
		slots:  make(chan struct{}, 1),
		logger: zap.New(core),
		admit:  func(context.Context, int) (bool, error) { return true, nil },
		model: func(ctx context.Context, account int, prompt string) (string, error) {
			deadline, ok := ctx.Deadline()
			if account != 42 || !ok || time.Until(deadline) > judgeTimeout {
				results <- errors.New("judge call has incorrect tenant or deadline")
			}
			requests <- prompt
			select {
			case <-release:
				return "B", nil
			case <-ctx.Done():
				return "A", ctx.Err()
			}
		},
	}
	facts := gateContext{cardStatus: "card_unavailable"}
	gate := &IntentGate{judge: j, reader: gateReadFunc(func(_ context.Context, account int, session string, _ TraceEvent, history bool) (gateContext, error) {
		if account != 42 || session != "private-session" || !history {
			t.Fatalf("bad context lookup: %d %s %t", account, session, history)
		}
		return facts, nil
	})}
	event := TraceEvent{Kind: ToolProposed, Source: "codex_cli", PromptID: "private-prompt", EventTimeMS: 5,
		ToolUseID: "private-tool-id", ToolName: "read", Prompt: "private prompt body",
		Arguments: json.RawMessage(`{"path":"/private-dir/.aws/credentials"}`)}
	check := func(status string) {
		t.Helper()
		got := gate.Evaluate(context.Background(), 42, "private-session", event, time.Now())
		if got.Reason != "credential_path" || got.JudgeSubmission != status {
			t.Fatalf("got %+v, want %s", got, status)
		}
	}
	check("intent_unavailable")
	facts.cardStatus = "ready"
	facts.card = IntentCard{Goal: "Fetch Jira tickets"}
	facts.history = []judgeAction{{Kind: ToolFailed, Outcome: OutcomeDenied, Tool: "read"}}
	facts.priorDenial = true
	check("submitted")
	select {
	case err := <-results:
		t.Fatal(err)
	case prompt := <-requests:
		for _, value := range []string{"private-prompt", "private-tool-id", "private-session", "private-dir", "private prompt body"} {
			if strings.Contains(prompt, value) {
				t.Errorf("prompt includes %q", value)
			}
		}
		for _, value := range []string{"Fetch Jira tickets", "credential_file", "tool_failed", "denied"} {
			if !strings.Contains(prompt, value) {
				t.Errorf("prompt omits %q", value)
			}
		}
	case <-time.After(time.Second):
		t.Fatal("model did not start")
	}
	check("busy")
	until := time.Now().Add(2 * time.Second)
	for time.Now().Before(until) {
		if entries := logs.FilterMessage("drift_realtime_judge_completed").All(); len(entries) > 0 {
			fields := entries[0].ContextMap()
			if fields["outcome"] != "timeout" || fields["verdict"] != "unavailable" {
				t.Fatalf("late model answer was accepted: %v", fields)
			}
			return
		}
		time.Sleep(time.Millisecond)
	}
	t.Fatal("judge did not publish completion")
}

func TestJudgeModelUsesExistingAgentGuardRoute(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost || r.URL.Path != "/guardrails/llm" {
			t.Errorf("unexpected request: %s %s", r.Method, r.URL.Path)
		}
		var request map[string]string
		if err := json.NewDecoder(r.Body).Decode(&request); err != nil || request["account_id"] != "42" || request["prompt"] != "evidence" {
			t.Errorf("unexpected model request: %v (%v)", request, err)
		}
		_, _ = w.Write([]byte(`{"content":"C"}`))
	}))
	defer server.Close()
	if reply, err := newJudgeModel(server.URL)(context.Background(), 42, "evidence"); err != nil || reply != "C" {
		t.Fatalf("got %q, %v", reply, err)
	}
}

func TestJudgeModelDoesNotForwardEvidenceOnRedirect(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/guardrails/llm" {
			t.Error("judge followed a redirect")
			return
		}
		http.Redirect(w, r, "/other", http.StatusTemporaryRedirect)
	}))
	defer server.Close()
	if _, err := newJudgeModel(server.URL)(context.Background(), 42, "evidence"); err == nil {
		t.Fatal("redirect accepted")
	}
}

func TestJudgeModelRejectsBadHTTPResponses(t *testing.T) {
	for _, tc := range []struct {
		code int
		body string
	}{
		{http.StatusBadGateway, `{"content":"A"}`},
		{http.StatusOK, `{"content":"A"}` + strings.Repeat(" ", 1024)},
		{http.StatusOK, `{"content":"A"}{"content":"B"}`},
	} {
		server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			w.WriteHeader(tc.code)
			_, _ = w.Write([]byte(tc.body))
		}))
		reply, err := newJudgeModel(server.URL)(context.Background(), 42, "evidence")
		server.Close()
		if err == nil || reply != "" {
			t.Fatalf("bad HTTP reply accepted: %q, %v", reply, err)
		}
	}
}
