package handlers

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/akto-api-security/guardrails-service/models"
	"github.com/akto-api-security/guardrails-service/pkg/auth"
	"github.com/akto-api-security/guardrails-service/pkg/drift"
	"github.com/akto-api-security/guardrails-service/pkg/validator"
	"github.com/gin-gonic/gin"
	"go.uber.org/zap"
)

func TestHooksAreIgnoredUntilAPolicyTurnsDetectionOn(t *testing.T) {
	on, writes := false, 0
	handler := &ValidationHandler{
		logger:       zap.NewNop(),
		rogueAgentOn: func() bool { return on },
		driftStore: recordTraceFunc(func(context.Context, int, string, drift.TraceEvent, time.Time) (drift.UpdateStatus, error) {
			writes++
			return drift.UpdateApplied, nil
		}),
	}
	req := &models.ValidateRequestParams{
		RequestHeaders: `{"x-claude-hook":"PreToolUse","x-akto-installer-akto_session_id":"s",
			"x-akto-installer-prompt_id":"p","x-akto-installer-tool_use_id":"t"}`,
		RequestPayload: `{"toolName":"Read","body":{"file_path":"a"}}`,
	}
	handler.observeEndpointHook(context.Background(), 42, req, "", false)
	if writes != 0 {
		t.Fatal("a hook was stored with every toggle off")
	}
	on = true
	handler.observeEndpointHook(context.Background(), 42, req, "", true) // the response side of a PreToolUse
	handler.observeEndpointHook(context.Background(), 42, req, "", false)
	if writes != 1 {
		t.Fatalf("writes=%d, want the request side only", writes)
	}
}

// No validator is set, so running any rule on the failure would panic.
func TestFailedToolCallIsStoredAndRunsNoRules(t *testing.T) {
	var stored drift.EventKind
	handler := &ValidationHandler{
		logger:       zap.NewNop(),
		rogueAgentOn: func() bool { return true },
		driftStore: recordTraceFunc(func(_ context.Context, account int, session string, event drift.TraceEvent, _ time.Time) (drift.UpdateStatus, error) {
			if account != 42 || session != "s" || event.PromptID != "p" {
				t.Fatalf("unexpected persistence scope: %d, %q, %+v", account, session, event)
			}
			stored = event.Kind
			return drift.UpdateApplied, nil
		}),
	}
	body, err := json.Marshal(map[string]string{
		"requestHeaders": `{"x-claude-hook":"PostToolUseFailure","x-akto-installer-akto_session_id":"s",
			"x-akto-installer-prompt_id":"p","x-akto-installer-tool_use_id":"t"}`,
		"requestPayload": `{"body":{"tool_name":"Bash","error":"AccessDenied"}}`,
	})
	if err != nil {
		t.Fatal(err)
	}
	rec := httptest.NewRecorder()
	c, _ := gin.CreateTestContext(rec)
	c.Request = httptest.NewRequest(http.MethodPost, "/validate/request", strings.NewReader(string(body)))
	c.Set(auth.AccountIDKey, 42)
	handler.ValidateRequest(c)
	if rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), `"Allowed":true`) || stored != drift.ToolFailed {
		t.Fatalf("%d %s stored=%q", rec.Code, rec.Body, stored)
	}
}

type recordTraceFunc func(context.Context, int, string, drift.TraceEvent, time.Time) (drift.UpdateStatus, error)

func (f recordTraceFunc) Record(ctx context.Context, account int, session string, event drift.TraceEvent, received time.Time) (drift.UpdateStatus, error) {
	return f(ctx, account, session, event, received)
}

func TestProposalsAreJudgedOnceStored(t *testing.T) {
	judged := make(chan drift.PolicyGroup, 4)
	status := drift.UpdateApplied
	handler := &ValidationHandler{
		logger: zap.NewNop(),
		rogueAgentPolicy: func(string, string, validator.RogueAgentScope) (string, []drift.PolicyGroup) {
			return "enabled", []drift.PolicyGroup{{Name: "p", Behaviour: "alert", Instructions: []string{"Flag credential reads."}}}
		},
		driftStore: recordTraceFunc(func(context.Context, int, string, drift.TraceEvent, time.Time) (drift.UpdateStatus, error) {
			return status, nil
		}),
		intentGate: decideFunc(func(group drift.PolicyGroup) drift.Decision {
			judged <- group
			return drift.Decision{Verdict: "aligned", Outcome: "completed"}
		}),
	}
	event := drift.TraceEvent{Kind: drift.ToolProposed, Source: "codex_cli", PromptID: "p", ToolUseID: "tool"}
	record := func() {
		handler.recordEndpointHook(context.Background(), 42, "s", event, hookRequest{}, time.Now())
	}
	record()
	status = drift.UpdateDuplicate
	record()
	status, event.Kind = drift.UpdateApplied, drift.ToolCompleted
	record()
	for range 2 {
		select {
		case group := <-judged:
			if len(group.Instructions) != 1 || group.Instructions[0] != "Flag credential reads." {
				t.Fatalf("unexpected instructions: %v", group.Instructions)
			}
		case <-time.After(time.Second):
			t.Fatal("a new or retried proposal was not judged")
		}
	}
	select {
	case <-judged:
		t.Fatal("a completion was judged")
	case <-time.After(50 * time.Millisecond):
	}
}

type traceAuditFunc func(int, string, drift.TraceEvent, []string) string

func (f traceAuditFunc) Submit(account int, session string, event drift.TraceEvent, instructions []string, _ func(string, string)) string {
	return f(account, session, event, instructions)
}

func TestAuditRunsOnlyForStoredBoundaries(t *testing.T) {
	status := drift.UpdateApplied
	var boundaries []drift.EventKind
	handler := &ValidationHandler{
		logger: zap.NewNop(),
		rogueAgentPolicy: func(_, _ string, scope validator.RogueAgentScope) (string, []drift.PolicyGroup) {
			instructions := []string{"Flag credential reads."}
			if scope != validator.RogueAgentTurnEnd {
				instructions = []string{"Check Jira writes.", "Flag credential reads."}
			}
			return "enabled", []drift.PolicyGroup{{Name: "p", Behaviour: "block", Instructions: instructions}}
		},
		driftStore: recordTraceFunc(func(context.Context, int, string, drift.TraceEvent, time.Time) (drift.UpdateStatus, error) {
			return status, nil
		}),
		traceAuditor: traceAuditFunc(func(account int, session string, event drift.TraceEvent, instructions []string) string {
			if account != 42 || session != "s" || event.PromptID != "p" {
				t.Fatalf("unexpected audit scope: %d %s %+v", account, session, event)
			}
			if len(instructions) != 1 || instructions[0] != "Flag credential reads." {
				t.Fatalf("audit used proposal policy instructions: %v", instructions)
			}
			boundaries = append(boundaries, event.Kind)
			return "submitted"
		}),
	}
	event := drift.TraceEvent{Kind: drift.PromptSubmitted, Source: "cursor", PromptID: "p"}
	record := func() {
		handler.recordEndpointHook(context.Background(), 42, "s", event, hookRequest{}, time.Now())
	}
	record()
	event.Kind = drift.TraceStopped
	record()
	status = drift.UpdateDuplicate
	record()
	status, event.Kind = drift.UpdateApplied, drift.ToolCompleted
	event.ToolUseID = "t"
	record()
	if len(boundaries) != 2 || boundaries[0] != drift.PromptSubmitted || boundaries[1] != drift.TraceStopped {
		t.Fatalf("audited unexpected boundaries: %v", boundaries)
	}
}

// The Compliance API reports calls that have already run, so there is nothing to hold back.
func TestComplianceCallsAreStoredAndNotJudgedLive(t *testing.T) {
	var stored []drift.EventKind
	handler := &ValidationHandler{
		logger:       zap.NewNop(),
		rogueAgentOn: func() bool { return true },
		driftStore: recordTraceFunc(func(_ context.Context, _ int, _ string, event drift.TraceEvent, _ time.Time) (drift.UpdateStatus, error) {
			stored = append(stored, event.Kind)
			return drift.UpdateApplied, nil
		}),
		rogueAgentPolicy: func(string, string, validator.RogueAgentScope) (string, []drift.PolicyGroup) {
			t.Error("a finished call was sent to be judged")
			return "policy_disabled", nil
		},
	}
	req := &models.ValidateRequestParams{
		Tag:            `{"ai-agent":"Claude Compliance"}`,
		RequestHeaders: `{"x-akto-installer-akto_session_id":"s","x-akto-installer-akto_message_id":"m"}`,
		Time:           "5000",
	}
	response := `{"role":"assistant","tool_calls":[{"id":"t1","name":"Bash","input":{}},{"id":"t2","name":"Read","input":{}}]}`
	if check := handler.observeEndpointHook(context.Background(), 42, req, response, true); check != nil || len(stored) != 2 {
		t.Fatalf("check=%v stored=%v", check, stored)
	}
}
