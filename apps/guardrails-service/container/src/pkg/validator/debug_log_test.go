package validator

import (
	"errors"
	"strings"
	"testing"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/pkg/logsink"
	"go.uber.org/zap"
	"go.uber.org/zap/zapcore"
	"go.uber.org/zap/zaptest/observer"
)

func TestTraceDecision(t *testing.T) {
	cases := []struct {
		name       string
		r          *mcp.ValidationResult
		activityID string
		err        error
		want       string
	}{
		{"error", &mcp.ValidationResult{Allowed: true}, "", errors.New("x"), decisionError},
		{"nil result", nil, "", nil, decisionError},
		{"pending approval", &mcp.ValidationResult{Allowed: false}, "act-1", nil, decisionPendingApproval},
		{"blocked", &mcp.ValidationResult{Allowed: false}, "", nil, decisionBlocked},
		{"modified", &mcp.ValidationResult{Allowed: true, Modified: true}, "", nil, decisionModified},
		{"unchecked", &mcp.ValidationResult{Allowed: true, Incomplete: true}, "", nil, decisionAllowedUnchecked},
		{"allowed", &mcp.ValidationResult{Allowed: true}, "", nil, decisionAllowed},
	}
	for _, c := range cases {
		if got := traceDecision(c.r, c.activityID, c.err); got != c.want {
			t.Errorf("%s: got %s, want %s", c.name, got, c.want)
		}
	}
}

func TestTraceVerdictLine(t *testing.T) {
	core, logs := observer.New(zapcore.DebugLevel)
	s := &Service{logger: zap.New(core)}

	s.traceVerdict(traceFlowRequest, "sess-1", "req-1", &mcp.ValidationResult{
		Allowed:   false,
		Reason:    "Blocked by policy",
		Behaviour: "block",
		Metadata: types.ThreatMetadata{
			PolicyName:   "Standard Policy",
			RuleViolated: "banTopics",
			Reason:       "asks how to build a weapon",
			RiskScore:    0.92,
		},
	}, "", nil, 42*time.Millisecond)

	entries := logs.All()
	if len(entries) != 1 {
		t.Fatalf("expected 1 trace line, got %d", len(entries))
	}
	e := entries[0]
	if e.Level != zapcore.DebugLevel || e.LoggerName != logsink.TraceLoggerName {
		t.Fatalf("trace line must be debug on %q, got %s on %q", logsink.TraceLoggerName, e.Level, e.LoggerName)
	}
	want := `[GUARDRAIL_TRACE] verdict flow=request requestID=req-1 sessionID=sess-1 decision=BLOCKED policy="Standard Policy" rule=banTopics reason="asks how to build a weapon" blockMessage="Blocked by policy" behaviour=block riskScore=0.92 latencyMs=42`
	if e.Message != want {
		t.Fatalf("unexpected trace line:\n got: %s\nwant: %s", e.Message, want)
	}
}

func TestTraceSkipsWhenDebugDisabled(t *testing.T) {
	core, logs := observer.New(zapcore.InfoLevel)
	s := &Service{logger: zap.New(core)}
	s.traceSkipped(traceFlowRequest, "sess-1", "req-1", "why")
	if logs.Len() != 0 {
		t.Fatalf("expected no trace lines when debug is disabled, got %d", logs.Len())
	}
	if strings.Contains(formatTraceKV([]any{"a", ""}), "a=") {
		t.Fatal("empty values must be omitted")
	}
}
