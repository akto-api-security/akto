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
			if account != 42 || session != "s" || event.Kind != drift.ToolFailed {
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
		"requestHeaders":  `{"x-akto-installer-akto_session_id":"s","x-akto-installer-prompt_id":"p","x-akto-installer-tool_use_id":"t"}`,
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

func TestIntentSubmissionRequiresFirstStoredAnchor(t *testing.T) {
	t.Setenv("INTENT_DRIFT_MODE", "shadow")
	core, logs := observer.New(zap.InfoLevel)
	status := drift.UpdateApplied
	handler := &ValidationHandler{
		logger: zap.New(core),
		driftStore: recordTraceFunc(func(context.Context, int, string, drift.TraceEvent, time.Time) (drift.UpdateStatus, error) {
			return status, nil
		}),
	}
	anchor := drift.TraceEvent{Kind: drift.PromptSubmitted, Source: "gemini_cli", PromptID: "p", Prompt: "Fetch Jira tickets"}
	now := time.Now()
	handler.recordEndpointHook(context.Background(), "42", 42, "s", anchor, nil, "inline", now)
	status = drift.UpdateDuplicate
	handler.recordEndpointHook(context.Background(), "42", 42, "s", anchor, nil, "inline", now)
	status = drift.UpdateApplied
	anchor.Kind, anchor.ToolUseID = drift.ToolProposed, "tool"
	handler.recordEndpointHook(context.Background(), "42", 42, "s", anchor, nil, "inline", now)
	entries := logs.FilterMessage("drift_event").All()
	if len(entries) != 3 || entries[0].ContextMap()["intent_card_submission"] != "disabled" {
		t.Fatalf("first stored anchor should check generator configuration: %+v", entries)
	}
	for _, entry := range entries[1:] {
		if _, ok := entry.ContextMap()["intent_card_submission"]; ok {
			t.Fatal("non-anchor or duplicate event reached the intent generator")
		}
	}
}

type toolGateFunc func(context.Context, int, string, drift.TraceEvent, time.Time) drift.GateResult

func (f toolGateFunc) Evaluate(ctx context.Context, account int, session string, event drift.TraceEvent, receivedAt time.Time) drift.GateResult {
	return f(ctx, account, session, event, receivedAt)
}

func TestShadowGateRunsOnlyForNewToolProposals(t *testing.T) {
	core, logs := observer.New(zap.InfoLevel)
	gateCalls := 0
	status := drift.UpdateApplied
	handler := &ValidationHandler{
		logger: zap.New(core),
		driftStore: recordTraceFunc(func(context.Context, int, string, drift.TraceEvent, time.Time) (drift.UpdateStatus, error) {
			return status, nil
		}),
		intentGate: toolGateFunc(func(_ context.Context, account int, session string, event drift.TraceEvent, _ time.Time) drift.GateResult {
			gateCalls++
			if account != 42 || session != "s" || event.ToolUseID != "tool" {
				t.Fatal("incorrect gate correlation")
			}
			return drift.GateResult{Decision: "review", Reason: "credential_path", CardStatus: "ready", JudgeSubmission: "submitted"}
		}),
	}
	event := drift.TraceEvent{Kind: drift.ToolProposed, Source: "codex_cli", PromptID: "p", ToolUseID: "tool"}
	start := time.Now()
	handler.recordEndpointHook(context.Background(), "42", 42, "s", event, nil, "inline", start)
	status = drift.UpdateDuplicate
	handler.recordEndpointHook(context.Background(), "42", 42, "s", event, nil, "inline", start)
	status = drift.UpdateApplied
	event.Kind = drift.ToolCompleted
	handler.recordEndpointHook(context.Background(), "42", 42, "s", event, nil, "inline", start)
	entries := logs.FilterMessage("drift_event").All()
	if gateCalls != 1 || len(entries) != 3 || entries[0].ContextMap()["intent_gate_decision"] != "review" ||
		entries[0].ContextMap()["realtime_judge_submission"] != "submitted" {
		t.Fatalf("gateCalls=%d events=%d", gateCalls, len(entries))
	}
	for _, entry := range entries[1:] {
		if _, ok := entry.ContextMap()["intent_gate_decision"]; ok {
			t.Fatal("retry or completion received gate decision")
		}
	}
}
