package validator

import (
	"errors"
	"testing"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/models"
	"github.com/akto-api-security/guardrails-service/pkg/logsink"
	"go.uber.org/zap"
	"go.uber.org/zap/zapcore"
	"go.uber.org/zap/zaptest/observer"
)

func TestCheckDecision(t *testing.T) {
	cases := []struct {
		name string
		c    checkLine
		want string
	}{
		{"error", checkLine{result: &mcp.ValidationResult{Allowed: true}, err: errors.New("x")}, decisionError},
		{"nil result", checkLine{}, decisionError},
		{"pending approval", checkLine{result: &mcp.ValidationResult{}, activityID: "act-1"}, decisionPendingApproval},
		{"blocked", checkLine{result: &mcp.ValidationResult{Allowed: false}}, decisionBlocked},
		{"modified", checkLine{result: &mcp.ValidationResult{Allowed: true, Modified: true}}, decisionModified},
		{"skipped", checkLine{result: &mcp.ValidationResult{Allowed: true}, skipped: "why"}, decisionSkipped},
		{"unchecked", checkLine{result: &mcp.ValidationResult{Allowed: true, Incomplete: true}}, decisionAllowedUnchecked},
		{"allowed", checkLine{result: &mcp.ValidationResult{Allowed: true}}, decisionAllowed},
	}
	for _, c := range cases {
		if got := checkDecision(c.c); got != c.want {
			t.Errorf("%s: got %s, want %s", c.name, got, c.want)
		}
	}
}

func TestLogCheckBlockedLine(t *testing.T) {
	core, logs := observer.New(zapcore.DebugLevel)
	s := &Service{logger: zap.New(core)}

	s.logCheck(checkLine{
		checked:   checkedRequest,
		method:    "POST",
		path:      "/tool/mcp_tool",
		server:    "6dd3166c.ai-agent.claude_cowork",
		source:    "ENDPOINT",
		account:   "1726615470",
		requestID: "req-1",
		policies:  []string{"test-pii", "Prompt injection policy"},
		result: &mcp.ValidationResult{
			Allowed:   false,
			Reason:    "Blocked by Akto\npolicy",
			Behaviour: "block",
			Metadata: types.ThreatMetadata{
				PolicyName:   "test-pii",
				RuleViolated: "PII-email",
				Reason:       "Blocked due to PII-email",
				Severity:     "MEDIUM",
				RiskScore:    0.923,
			},
		},
		took: 42 * time.Millisecond,
	})

	entries := logs.All()
	if len(entries) != 1 {
		t.Fatalf("expected 1 line, got %d", len(entries))
	}
	e := entries[0]
	if e.Level != zapcore.DebugLevel || e.LoggerName != logsink.DebugLoggerName {
		t.Fatalf("line must be debug on %q, got %s on %q", logsink.DebugLoggerName, e.Level, e.LoggerName)
	}
	want := "[GUARDRAIL_DEBUG] DECISION: BLOCKED | CHECKED: REQUEST | ENDPOINT: POST /tool/mcp_tool | SERVER: 6dd3166c.ai-agent.claude_cowork | POLICIES CHECKED: test-pii, Prompt injection policy | VIOLATED POLICY: test-pii | RULE: PII-email | REASON: Blocked due to PII-email | MESSAGE SHOWN: Blocked by Akto policy | ACTION: block | SEVERITY: MEDIUM | RISK SCORE: 0.92 | SOURCE: ENDPOINT | ACCOUNT: 1726615470 | REQUEST ID: req-1 | TOOK: 42ms"
	if e.Message != want {
		t.Fatalf("unexpected line:\n got: %s\nwant: %s", e.Message, want)
	}
}

func TestLogCheckSkippedLine(t *testing.T) {
	core, logs := observer.New(zapcore.DebugLevel)
	s := &Service{logger: zap.New(core)}
	info := &checkInfo{}
	info.skip("host+path is in GUARDRAILS_SKIP_PATHS")
	s.logCheck(checkLineFor(checkedResponse, &models.ValidateRequestParams{Method: "GET", Path: "/health"}, "", "", info,
		&mcp.ValidationResult{Allowed: true}, "", nil, 0))
	want := "[GUARDRAIL_DEBUG] DECISION: SKIPPED | CHECKED: RESPONSE | ENDPOINT: GET /health | WHY SKIPPED: host+path is in GUARDRAILS_SKIP_PATHS"
	if got := logs.All()[0].Message; got != want {
		t.Fatalf("unexpected line:\n got: %s\nwant: %s", got, want)
	}
}

func TestLogCheckSilentWhenDebugDisabled(t *testing.T) {
	core, logs := observer.New(zapcore.InfoLevel)
	s := &Service{logger: zap.New(core)}
	s.logCheck(checkLine{checked: checkedRequest, result: &mcp.ValidationResult{Allowed: true}})
	if logs.Len() != 0 {
		t.Fatalf("expected no lines when debug is disabled, got %d", logs.Len())
	}
}

func TestCheckInfoNilSafe(t *testing.T) {
	var info *checkInfo
	info.skip("x")
	info.applied("srv", nil)
}
