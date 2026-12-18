package drift

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestJudgeWorkerContract(t *testing.T) {
	for _, tc := range []struct {
		code                   int
		body, verdict, outcome string
	}{
		{200, `{"verdict":"drift","outcome":"completed"}`, "drift", "completed"},
		{504, `{"verdict":"unavailable","outcome":"timeout"}`, "unavailable", "timeout"},
		{502, `{"verdict":"aligned","outcome":"completed"}`, "unavailable", "invalid_reply"},
		{200, `{"verdict":"aligned","outcome":"completed"}` + strings.Repeat(" ", 1024), "unavailable", "invalid_reply"},
		{307, `{}`, "unavailable", "invalid_reply"},
	} {
		server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.Method != http.MethodPost || r.URL.Path != "/guardrails/rogue-agent" || r.Header.Get("Authorization") != "Bearer fixture" {
				t.Errorf("incorrect evaluator request: %s %s", r.Method, r.URL.Path)
			}
			var input judgeInput
			if err := json.NewDecoder(r.Body).Decode(&input); err != nil || input.Account != 42 || input.Task != "Fetch Jira tickets" {
				t.Errorf("incorrect input: %+v %v", input, err)
			}
			w.Header().Set("Location", "/other")
			w.WriteHeader(tc.code)
			_, _ = w.Write([]byte(tc.body))
		}))
		got := newJudgeModel(server.URL, "fixture")(context.Background(), judgeInput{Account: 42, Task: "Fetch Jira tickets"})
		server.Close()
		if got.Verdict != tc.verdict || got.Outcome != tc.outcome {
			t.Errorf("status %d: got %+v, want %s/%s", tc.code, got, tc.verdict, tc.outcome)
		}
	}
}

func TestJudgeRateAndCancellation(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	calls := 0
	j := &RealtimeJudge{
		admit: func(context.Context, int) (bool, error) { return false, nil },
		model: func(context.Context, judgeInput) judgeResult {
			calls++
			cancel()
			return judgeResult{"aligned", "completed"}
		},
	}
	if got := j.evaluate(ctx, judgeInput{}); got.Outcome != "rate_limited" || calls != 0 {
		t.Fatalf("rate-limited call reached model: %+v", got)
	}
	j.admit = func(context.Context, int) (bool, error) { return true, nil }
	if got := j.evaluate(ctx, judgeInput{}); got != unavailableJudge("canceled") || calls != 1 {
		t.Fatalf("canceled result accepted: %+v", got)
	}
}
