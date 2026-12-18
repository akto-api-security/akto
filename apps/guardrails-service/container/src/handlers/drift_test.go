package handlers

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/akto-api-security/guardrails-service/models"
	"github.com/akto-api-security/guardrails-service/pkg/auth"
	"github.com/akto-api-security/guardrails-service/pkg/drift"
	"github.com/gin-gonic/gin"
	"go.uber.org/zap"
	"go.uber.org/zap/zaptest/observer"
)

func TestObserveEndpointHookShadow(t *testing.T) {
	core, logs := observer.New(zap.InfoLevel)
	handler := &ValidationHandler{logger: zap.New(core)}
	req := &models.ValidateRequestParams{
		AktoAccountID: "1234",
		RequestHeaders: `{"x-claude-hook":"PreToolUse","x-akto-installer-akto_session_id":"private-session",
			"x-akto-installer-prompt_id":"private-prompt","x-akto-installer-tool_use_id":"private-tool-use"}`,
		RequestPayload: `{"toolName":"Read","body":{"file_path":"/private-path"}}`,
		Time:           "1760000000000",
	}
	for _, mode := range []string{"", "off", "enforce"} {
		t.Setenv("INTENT_DRIFT_MODE", mode)
		handler.observeEndpointHook(context.Background(), "42", 42, req, "", false)
	}
	if logs.Len() != 0 {
		t.Fatal("shadow observer ran with shadow mode disabled")
	}

	t.Setenv("INTENT_DRIFT_MODE", "shadow")
	handler.observeEndpointHook(context.Background(), "42", 42, req, "", true)
	handler.observeEndpointHook(context.Background(), "42", 42, req, "", false)
	handler.observeEndpointHook(context.Background(), "", 0, req, "", false)
	entries := logs.FilterMessage("drift_event").All()
	if len(entries) != 2 {
		t.Fatalf("got %d events; want one from each request-side call", len(entries))
	}
	observed := entries[0].ContextMap()
	if observed["account"] != "42" || observed["status"] != "observed" || observed["operation"] != "read" ||
		observed["state_status"] != "unconfigured" {
		t.Fatalf("unexpected observation: %v", observed)
	}
	for key, value := range observed {
		switch value {
		case "private-session", "private-prompt", "private-tool-use", "/private-path":
			t.Fatalf("observation leaked %s", key)
		}
	}
	unbound := entries[1].ContextMap()
	if unbound["status"] != "account_unavailable" || unbound["account"] != "" {
		t.Fatalf("caller-supplied account became trusted: %v", unbound)
	}
}

func TestEndpointObservationReceiver(t *testing.T) {
	core, logs := observer.New(zap.InfoLevel)
	count := 0
	handler := &ValidationHandler{
		logger: zap.New(core),
		driftStore: recordTraceFunc(func(_ context.Context, account int, session string, event drift.TraceEvent, _ time.Time) (drift.UpdateStatus, error) {
			count++
			if account != 42 || session != "s" || event.PromptID != "s:2" || event.Kind != drift.ToolFailed {
				t.Fatalf("unexpected persistence scope: %d, %q, %+v", account, session, event)
			}
			return drift.UpdateApplied, nil
		}),
	}
	router := gin.New()
	router.POST("/observe", func(c *gin.Context) {
		if c.GetHeader("Authorization") == "test-verified-token" {
			c.Set(auth.AccountIDKey, 42)
		}
		handler.ObserveEndpointHook(c)
	})
	request := func(body string, authenticated bool) *httptest.ResponseRecorder {
		t.Helper()
		req := httptest.NewRequest(http.MethodPost, "/observe", strings.NewReader(body))
		if authenticated {
			req.Header.Set("Authorization", "test-verified-token")
		}
		rec := httptest.NewRecorder()
		router.ServeHTTP(rec, req)
		return rec
	}
	body, err := json.Marshal(map[string]string{
		"akto_account_id": "untrusted",
		"tag":             `{"ai-agent":"cursor","hook":"PostToolUseFailure"}`,
		"requestHeaders":  `{"x-akto-installer-akto_session_id":"s","x-akto-installer-akto_message_id":"s:2","x-akto-installer-tool_use_id":"t"}`,
		"requestPayload":  `{"body":{"tool_name":"exec_command","error":"AccessDenied private-error"}}`,
	})
	if err != nil {
		t.Fatal(err)
	}
	t.Setenv("INTENT_DRIFT_MODE", "off")
	if rec := request(string(body), true); rec.Code != http.StatusServiceUnavailable {
		t.Fatalf("mode off: %d %s", rec.Code, rec.Body)
	}
	t.Setenv("INTENT_DRIFT_MODE", "shadow")
	if rec := request(string(body), false); rec.Code != http.StatusUnauthorized {
		t.Fatalf("unverified account: %d %s", rec.Code, rec.Body)
	}
	if rec := request(string(body)+strings.Repeat(" ", maxEndpointObservationBytes), true); rec.Code != http.StatusRequestEntityTooLarge {
		t.Fatalf("oversized body: %d %s", rec.Code, rec.Body)
	}
	if rec := request(string(body), true); rec.Code != http.StatusAccepted || strings.Contains(rec.Body.String(), "allowed") ||
		!strings.Contains(rec.Body.String(), `"state_status":"applied"`) {
		t.Fatalf("expected observation acknowledgement: %d %s", rec.Code, rec.Body)
	}
	if count != 1 {
		t.Fatalf("persisted %d events, want one verified observation", count)
	}
	entries := logs.FilterMessage("drift_event").All()
	if len(entries) != 1 {
		t.Fatalf("expected one accepted observation, got %d", len(entries))
	}
	event := entries[0].ContextMap()
	if event["account"] != "42" || event["delivery"] != "ingestion" || event["outcome"] != "denied" ||
		event["connector"] != "cursor" {
		t.Fatalf("unexpected log: %v", event)
	}
	for key, value := range event {
		if text, ok := value.(string); ok && strings.Contains(text, "private-error") {
			t.Fatalf("raw error text in %s", key)
		}
	}
}

type recordTraceFunc func(context.Context, int, string, drift.TraceEvent, time.Time) (drift.UpdateStatus, error)

func (f recordTraceFunc) Record(ctx context.Context, account int, session string, event drift.TraceEvent, received time.Time) (drift.UpdateStatus, error) {
	return f(ctx, account, session, event, received)
}

func TestInlineShadowStateFailureAndUnverifiedTenant(t *testing.T) {
	t.Setenv("INTENT_DRIFT_MODE", "shadow")
	core, logs := observer.New(zap.InfoLevel)
	writes := 0
	handler := &ValidationHandler{
		logger: zap.New(core),
		driftStore: recordTraceFunc(func(_ context.Context, account int, session string, event drift.TraceEvent, _ time.Time) (drift.UpdateStatus, error) {
			writes++
			return "", errors.New("Redis details should stay private")
		}),
	}
	req := &models.ValidateRequestParams{
		AktoAccountID: "untrusted",
		RequestHeaders: `{"x-codex-hook":"PreToolUse","x-akto-installer-akto_session_id":"s",
			"x-akto-installer-prompt_id":"p","x-akto-installer-tool_use_id":"t"}`,
		RequestPayload: `{"toolName":"read","body":{}}`,
	}
	handler.observeEndpointHook(context.Background(), "42", 0, req, "", false)
	handler.observeEndpointHook(context.Background(), "42", 42, req, "", false)
	entries := logs.FilterMessage("drift_event").All()
	if writes != 1 || len(entries) != 2 {
		t.Fatalf("writes=%d entries=%d", writes, len(entries))
	}
	if entries[0].ContextMap()["state_status"] != "account_unverified" ||
		entries[1].ContextMap()["state_status"] != "redis_error" {
		t.Fatalf("unexpected persistence statuses: %+v", entries)
	}
}

type toolGateFunc func(context.Context, int, string, drift.TraceEvent, []string, time.Time) drift.GateResult

func (f toolGateFunc) Evaluate(ctx context.Context, account int, session string, event drift.TraceEvent, instructions []string, receivedAt time.Time) drift.GateResult {
	return f(ctx, account, session, event, instructions, receivedAt)
}

func TestShadowGateRunsOnlyForNewToolProposals(t *testing.T) {
	core, logs := observer.New(zap.InfoLevel)
	gateCalls := 0
	status := drift.UpdateApplied
	policy := "policy_disabled"
	handler := &ValidationHandler{
		logger: zap.New(core),
		rogueAgentPolicy: func(int, string, string, bool) (string, []string) {
			return policy, []string{"Flag credential reads."}
		},
		driftStore: recordTraceFunc(func(context.Context, int, string, drift.TraceEvent, time.Time) (drift.UpdateStatus, error) {
			return status, nil
		}),
		intentGate: toolGateFunc(func(_ context.Context, account int, session string, event drift.TraceEvent, instructions []string, _ time.Time) drift.GateResult {
			gateCalls++
			if account != 42 || session != "s" || event.ToolUseID != "tool" {
				t.Fatal("incorrect gate correlation")
			}
			if len(instructions) != 1 || instructions[0] != "Flag credential reads." {
				t.Fatalf("unexpected gate instructions: %v", instructions)
			}
			return drift.GateResult{Decision: "review", Reason: "credential_path", TaskStatus: "ready", JudgeSubmission: "submitted"}
		}),
	}
	event := drift.TraceEvent{Kind: drift.ToolProposed, Source: "codex_cli", PromptID: "p", ToolUseID: "tool"}
	start := time.Now()
	handler.recordEndpointHook(context.Background(), "42", 42, "s", event, nil, "inline", "", "", start)
	policy = "enabled"
	handler.recordEndpointHook(context.Background(), "42", 42, "s", event, nil, "inline", "", "", start)
	status = drift.UpdateDuplicate
	handler.recordEndpointHook(context.Background(), "42", 42, "s", event, nil, "inline", "", "", start)
	status = drift.UpdateApplied
	event.Kind = drift.ToolCompleted
	handler.recordEndpointHook(context.Background(), "42", 42, "s", event, nil, "inline", "", "", start)
	entries := logs.FilterMessage("drift_event").All()
	if gateCalls != 1 || len(entries) != 4 || entries[1].ContextMap()["intent_gate_decision"] != "review" ||
		entries[1].ContextMap()["realtime_judge_submission"] != "submitted" {
		t.Fatalf("gateCalls=%d events=%d", gateCalls, len(entries))
	}
	for _, entry := range append(entries[:1], entries[2:]...) {
		if _, ok := entry.ContextMap()["intent_gate_decision"]; ok {
			t.Fatal("retry or completion received gate decision")
		}
	}
}

type traceAuditFunc func(int, string, drift.TraceEvent, []string) string

func (f traceAuditFunc) Submit(account int, session string, event drift.TraceEvent, instructions []string) string {
	return f(account, session, event, instructions)
}

func TestShadowAuditRunsOnlyForStoredBoundaries(t *testing.T) {
	core, logs := observer.New(zap.InfoLevel)
	status := drift.UpdateApplied
	var boundaries []drift.EventKind
	handler := &ValidationHandler{
		logger: zap.New(core),
		rogueAgentPolicy: func(_ int, _, _ string, boundary bool) (string, []string) {
			if boundary {
				return "enabled", []string{"Flag credential reads."}
			}
			return "enabled", []string{"Check Jira writes.", "Flag credential reads."}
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
	record := func(delivery string) {
		handler.recordEndpointHook(context.Background(), "42", 42, "s", event, nil, delivery, "", "", time.Now())
	}
	record("inline")
	event.Kind = drift.TraceStopped
	record("ingestion")
	status = drift.UpdateDuplicate
	record("inline")
	status, event.Kind = drift.UpdateApplied, drift.ToolCompleted
	event.ToolUseID = "t"
	record("inline")
	if len(boundaries) != 2 || boundaries[0] != drift.PromptSubmitted || boundaries[1] != drift.TraceStopped {
		t.Fatalf("audited unexpected boundaries: %v", boundaries)
	}
	entries := logs.FilterMessage("drift_event").All()
	if len(entries) != 4 || entries[0].ContextMap()["async_audit_submission"] != "submitted" ||
		entries[1].ContextMap()["async_audit_submission"] != "submitted" {
		t.Fatalf("missing shadow audit status: %v", entries)
	}
}
