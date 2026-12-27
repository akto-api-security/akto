package handlers

import (
	"context"
	"testing"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/guardrails-service/models"
	"github.com/akto-api-security/guardrails-service/pkg/drift"
	"github.com/akto-api-security/guardrails-service/pkg/validator"
	"go.uber.org/zap"
)

type decideFunc func(drift.PolicyGroup) drift.Decision

func (f decideFunc) Decide(_ context.Context, _ int, _ string, _ drift.TraceEvent, group drift.PolicyGroup) drift.Decision {
	return f(group)
}

type enforceFixture struct {
	handler  *ValidationHandler
	reports  chan rogueFinding
	skips    chan mcp.SkippedCheck
	decision drift.Decision
	status   drift.UpdateStatus
	groups   []drift.PolicyGroup
}

func newEnforceFixture(t *testing.T) *enforceFixture {
	t.Setenv("INTENT_DRIFT_MODE", "enforce")
	f := &enforceFixture{reports: make(chan rogueFinding, 4), skips: make(chan mcp.SkippedCheck, 4),
		decision: drift.Decision{Verdict: "drift", Outcome: "completed"}, status: drift.UpdateApplied,
		groups: []drift.PolicyGroup{{Name: "p", Behaviour: "block", Severity: "HIGH"}}}
	f.handler = &ValidationHandler{
		logger: zap.NewNop(),
		rogueAgentPolicy: func(string, string, validator.RogueAgentScope) (string, []drift.PolicyGroup) {
			return "enabled", f.groups
		},
		driftStore: recordTraceFunc(func(context.Context, int, string, drift.TraceEvent, time.Time) (drift.UpdateStatus, error) {
			return f.status, nil
		}),
		intentGate:    decideFunc(func(drift.PolicyGroup) drift.Decision { return f.decision }),
		reportFinding: func(_ context.Context, finding rogueFinding) error { f.reports <- finding; return nil },
		recordSkip:    func(skip mcp.SkippedCheck) { f.skips <- skip },
	}
	return f
}

func (f *enforceFixture) propose(responseSide bool) *driftCheck {
	return f.handler.observeEndpointHook(context.Background(), "42", 42, &models.ValidateRequestParams{
		RequestHeaders: `{"x-claude-hook":"PreToolUse","x-akto-installer-akto_session_id":"s",
			"x-akto-installer-prompt_id":"p","x-akto-installer-tool_use_id":"t"}`,
		RequestPayload: `{"toolName":"Read","body":{"file_path":"a"}}`,
	}, "", responseSide)
}

func (f *enforceFixture) reported(t *testing.T) rogueFinding {
	t.Helper()
	select {
	case finding := <-f.reports:
		return finding
	case <-time.After(time.Second):
		t.Fatal("finding was not reported")
		return rogueFinding{}
	}
}

func allowed() *mcp.ValidationResult { return &mcp.ValidationResult{Allowed: true} }

func TestEnforcingPolicyAnswersWithItsBehaviour(t *testing.T) {
	for _, behaviour := range []string{"block", "warn", "approval"} {
		f := newEnforceFixture(t)
		f.groups[0].Behaviour = behaviour
		result, activity := f.propose(false).apply(allowed(), "pending-id")
		if result.Allowed || result.Behaviour != behaviour || result.Metadata.PolicyName != "p" ||
			result.Metadata.RuleViolated != rogueAgentRule || activity != "" {
			t.Fatalf("%s: %+v activity=%q", behaviour, result, activity)
		}
		if got := f.reported(t); got.behaviour != behaviour {
			t.Fatalf("%s reported as %s", behaviour, got.behaviour)
		}
	}
}

func TestAlertPolicyAllowsAndReports(t *testing.T) {
	f := newEnforceFixture(t)
	f.groups[0].Behaviour = "alert"
	if check := f.propose(false); check != nil {
		t.Fatal("an alert-only check held up the answer")
	}
	if got := f.reported(t); got.behaviour != "alert" {
		t.Fatalf("reported as %s", got.behaviour)
	}
}

func TestUncheckedCallIsAllowedAndCounted(t *testing.T) {
	f := newEnforceFixture(t)
	f.decision = drift.Decision{Verdict: "unavailable", Outcome: "timeout"}
	result, _ := f.propose(false).apply(allowed(), "")
	if !result.Allowed || !result.Incomplete {
		t.Fatalf("did not fail open: %+v", result)
	}
	if skip := <-f.skips; skip.Reason != "timeout" || skip.Policy != "p" || skip.Rule != rogueAgentRule || skip.AccountID != "42" {
		t.Fatalf("skip: %+v", skip)
	}
	f.status = drift.UpdateStatus("")
	f.handler.driftStore = nil
	if check := f.propose(false); check != nil {
		t.Fatal("judged a call whose state was not stored")
	}
	if skip := <-f.skips; skip.Reason != "state_unconfigured" {
		t.Fatalf("skip: %+v", skip)
	}
}

func TestAlignedOrRetriedVerdictsAreNotReportedAgain(t *testing.T) {
	f := newEnforceFixture(t)
	f.decision = drift.Decision{Verdict: "aligned", Outcome: "completed"}
	if result, _ := f.propose(false).apply(allowed(), ""); !result.Allowed {
		t.Fatalf("aligned call was stopped: %+v", result)
	}
	f.decision = drift.Decision{Verdict: "drift", Outcome: "completed", Cached: true}
	f.status = drift.UpdateDuplicate
	if result, _ := f.propose(false).apply(allowed(), ""); result.Allowed {
		t.Fatal("a retried call got through")
	}
	select {
	case got := <-f.reports:
		t.Fatalf("reported again: %+v", got)
	case <-time.After(50 * time.Millisecond):
	}
}

func TestStrongerVerdictWins(t *testing.T) {
	for _, tc := range []struct {
		drift, rule string
		want        string
	}{
		{"block", "warn", "block"},
		{"warn", "block", "block"},
		{"warn", "alert", "warn"},
		{"block", "block", "block"},
	} {
		f := newEnforceFixture(t)
		f.groups[0].Behaviour = tc.drift
		rule := &mcp.ValidationResult{Allowed: false, Behaviour: tc.rule, Reason: "rule"}
		result, _ := f.propose(false).apply(rule, "")
		if result.Behaviour != tc.want || (tc.rule == tc.want && result.Reason != "rule") {
			t.Errorf("drift %s against rule %s: %+v", tc.drift, tc.rule, result)
		}
	}
}

func TestNothingIsStoppedOutsideAnAwaitedEnforcingCheck(t *testing.T) {
	f := newEnforceFixture(t)
	t.Setenv("INTENT_DRIFT_MODE", "shadow")
	if f.propose(false) != nil {
		t.Fatal("shadow mode held up the answer")
	}
	t.Setenv("INTENT_DRIFT_MODE", "enforce")
	f.handler.pathSkipped = func(string, string) bool { return true }
	if f.propose(false) != nil {
		t.Fatal("a skipped path was checked")
	}
	if len(f.reports) != 0 {
		t.Fatal("shadow or skipped call was reported")
	}
}

func TestShadowVerdictsAreOnlyLogged(t *testing.T) {
	for _, decision := range []drift.Decision{
		{Verdict: "drift", Outcome: "completed"},
		{Verdict: "unavailable", Outcome: "timeout"},
	} {
		f := newEnforceFixture(t)
		t.Setenv("INTENT_DRIFT_MODE", "shadow")
		judged := make(chan struct{}, 1)
		f.handler.intentGate = decideFunc(func(drift.PolicyGroup) drift.Decision {
			judged <- struct{}{}
			return decision
		})
		if f.propose(false) != nil {
			t.Fatal("shadow mode held up the answer")
		}
		<-judged
		select {
		case got := <-f.reports:
			t.Fatalf("shadow mode reported: %+v", got)
		case got := <-f.skips:
			t.Fatalf("shadow mode counted a skip: %+v", got)
		case <-time.After(50 * time.Millisecond):
		}
	}
}

func TestForwardedObservationOnlyAlerts(t *testing.T) {
	f := newEnforceFixture(t)
	event := drift.TraceEvent{Kind: drift.ToolProposed, Source: "cursor", PromptID: "p", ToolUseID: "t"}
	_, _, check := f.handler.recordEndpointHook(context.Background(), "42", 42, "s", event, nil, "ingestion", hookRequest{}, time.Now())
	if check != nil {
		t.Fatal("an ingestion-only call waited for a verdict")
	}
	if got := f.reported(t); got.behaviour != "alert" {
		t.Fatalf("an already-run call was reported as %s", got.behaviour)
	}
}
