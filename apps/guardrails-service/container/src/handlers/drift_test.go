package handlers

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/akto-api-security/guardrails-service/models"
	"github.com/akto-api-security/guardrails-service/pkg/auth"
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
		handler.observeEndpointHook("42", req, "", false)
	}
	if logs.Len() != 0 {
		t.Fatal("shadow observer ran with shadow mode disabled")
	}

	t.Setenv("INTENT_DRIFT_MODE", "shadow")
	handler.observeEndpointHook("42", req, "", true)
	handler.observeEndpointHook("42", req, "", false)
	handler.observeEndpointHook("", req, "", false)
	entries := logs.FilterMessage("drift_event").All()
	if len(entries) != 2 {
		t.Fatalf("got %d events; want one from each request-side call", len(entries))
	}
	observed := entries[0].ContextMap()
	if observed["account"] != "42" || observed["status"] != "observed" || observed["operation"] != "read" {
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
	handler := &ValidationHandler{logger: zap.New(core)}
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
	if rec := request(string(body), true); rec.Code != http.StatusAccepted || strings.Contains(rec.Body.String(), "allowed") {
		t.Fatalf("expected observation acknowledgement: %d %s", rec.Code, rec.Body)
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
