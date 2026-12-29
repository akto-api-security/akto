package validator

import (
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"go.uber.org/zap"
)

func withPrompt(policy types.Policy, prompt string) types.Policy {
	policy.RogueAgentDetectionEnabled, policy.RogueAgentDetectionPrompt = true, prompt
	return policy
}

func scopeOf(turnEnd bool) RogueAgentScope {
	if turnEnd {
		return RogueAgentTurnEnd
	}
	return RogueAgentCall
}

// instructionsFor flattens the groups to every instruction the policies contributed.
func instructionsFor(s *Service, headers string, scope RogueAgentScope) (string, []string) {
	status, groups := s.RogueAgentPolicies(headers, "", scope)
	var all []string
	for _, group := range groups {
		all = append(all, group.Instructions...)
	}
	return status, all
}

func TestRogueAgentToggleRequiresAnApplicablePolicy(t *testing.T) {
	policy := types.Policy{Info: types.PolicyInfo{Name: "jira-policy"}, ContextSource: "ENDPOINT",
		RogueAgentDetectionEnabled: true, SelectedMcpServers: map[string]struct{}{"jira.example.com": {}}}
	s := Service{logger: zap.NewNop(), cache: &policyCache{
		policies: []types.Policy{policy},
	}}
	if got, _ := instructionsFor(&s, "", RogueAgentCall); got != "policy_unavailable" {
		t.Fatalf("unloaded policy cache: %s", got)
	}
	s.cache.lastFetched = time.Now()
	for _, tc := range []struct {
		headers  string
		boundary bool
		status   string
	}{
		{`{"host":"jira.example.com"}`, false, "enabled"},
		{`{"host":"other.example.com"}`, false, "policy_out_of_scope"},
		{"", false, "policy_out_of_scope"},
		{`{"host":"jira.example.com"}`, true, "policy_out_of_scope"},
	} {
		if got, _ := instructionsFor(&s, tc.headers, scopeOf(tc.boundary)); got != tc.status {
			t.Errorf("headers %q boundary=%t: got %s want %s", tc.headers, tc.boundary, got, tc.status)
		}
	}
	s.cache.policies[0].ApplyToAllServers = true
	if got, _ := instructionsFor(&s, "", RogueAgentTurnEnd); got != "enabled" {
		t.Fatalf("all-server boundary was not eligible: %s", got)
	}
	s.cache.policies[0].SkipEnterpriseAccounts = true
	if got, _ := instructionsFor(&s, "", RogueAgentTurnEnd); got != "policy_identity_unavailable" {
		t.Fatalf("unverified hook identity applied a targeted policy: %s", got)
	}
	s.cache.policies[0].RogueAgentDetectionEnabled = false
	if got, _ := instructionsFor(&s, "", RogueAgentCall); got != "policy_disabled" {
		t.Fatalf("absent toggle enabled detection: %s", got)
	}
}

func TestRogueAgentInstructionsFollowEachPolicyScope(t *testing.T) {
	scoped := types.Policy{Info: types.PolicyInfo{Name: "same-name"}, ContextSource: "ENDPOINT",
		SelectedMcpServers: map[string]struct{}{"jira.example.com": {}}}
	global := types.Policy{Info: scoped.Info, ContextSource: "ENDPOINT", ApplyToAllServers: true}
	s := Service{logger: zap.NewNop(), cache: &policyCache{
		lastFetched: time.Now(),
		policies: []types.Policy{
			withPrompt(scoped, "Require approval for Jira writes."),
			withPrompt(global, "Flag credential reads."),
			withPrompt(global, "Flag credential reads."),
		},
	}}
	headers := `{"host":"jira.example.com"}`
	for _, tc := range []struct {
		boundary bool
		want     []string
	}{
		{false, []string{"Flag credential reads.", "Require approval for Jira writes."}},
		{true, []string{"Flag credential reads."}},
	} {
		status, instructions := instructionsFor(&s, headers, scopeOf(tc.boundary))
		if status != "enabled" || !slices.Equal(instructions, tc.want) {
			t.Fatalf("boundary=%t: status=%s instructions=%q", tc.boundary, status, instructions)
		}
	}
	s.cache.policies[0].RogueAgentDetectionPrompt = strings.Repeat("é", maxRogueAgentInstructionBytes/2)
	if status, instructions := instructionsFor(&s, headers, RogueAgentCall); status != "policy_instructions_too_large" || len(instructions) != 0 {
		t.Fatalf("over-budget policy instructions: status=%s count=%d", status, len(instructions))
	}
}

func TestRogueAgentDetectionReadsEndpointPoliciesOnly(t *testing.T) {
	for source, want := range map[string]string{"ENDPOINT": "enabled", "AGENTIC": "policy_disabled", "": "policy_disabled"} {
		s := Service{logger: zap.NewNop(), cache: &policyCache{
			lastFetched: time.Now(),
			policies:    []types.Policy{{ContextSource: source, ApplyToAllServers: true, RogueAgentDetectionEnabled: true}},
		}}
		if got, _ := instructionsFor(&s, "", RogueAgentTurnEnd); got != want {
			t.Errorf("context source %q: got %s want %s", source, got, want)
		}
	}
}

func TestRogueAgentPoliciesSplitByBehaviourAndTakeTheStrictest(t *testing.T) {
	policy := func(name, behaviour, prompt string) types.Policy {
		return withPrompt(types.Policy{Info: types.PolicyInfo{Name: name}, ContextSource: "ENDPOINT",
			ApplyToAllServers: true, Behaviour: behaviour, Severity: "HIGH"}, prompt)
	}
	s := Service{logger: zap.NewNop(), cache: &policyCache{lastFetched: time.Now(), policies: []types.Policy{
		policy("alerts", "alert", "Watch Jira."),
		policy("warns", "warn", "Ask before deploys."),
		policy("blocks", "Block", "Never read credentials."),
		policy("unset", "", ""),
		{Info: types.PolicyInfo{Name: "off"}, ContextSource: "ENDPOINT", ApplyToAllServers: true, Behaviour: "block"},
	}}}
	status, groups := s.RogueAgentPolicies("", "", RogueAgentCall)
	if status != "enabled" || len(groups) != 2 {
		t.Fatalf("status=%s groups=%+v", status, groups)
	}
	if groups[0].Name != "blocks" || groups[0].Behaviour != "block" || groups[0].Alerts() ||
		!slices.Equal(groups[0].Instructions, []string{"Ask before deploys.", "Never read credentials."}) {
		t.Fatalf("enforcing group: %+v", groups[0])
	}
	if groups[1].Name != "alerts" || !groups[1].Alerts() || !slices.Equal(groups[1].Instructions, []string{"Watch Jira."}) {
		t.Fatalf("alert group: %+v", groups[1])
	}
}

func TestRogueAgentServerScopedPolicyStillCapturesThePrompt(t *testing.T) {
	s := Service{logger: zap.NewNop(), cache: &policyCache{lastFetched: time.Now(), policies: []types.Policy{types.Policy{ContextSource: "ENDPOINT", RogueAgentDetectionEnabled: true, SelectedMcpServers: map[string]struct{}{"jira.example.com": {}}}}}}
	if status, _ := s.RogueAgentPolicies("", "", RogueAgentCapture); status != "enabled" {
		t.Fatalf("prompt for a server-scoped policy was not captured: %s", status)
	}
	if status, _ := s.RogueAgentPolicies("", "", RogueAgentTurnEnd); status != "policy_out_of_scope" {
		t.Fatalf("server-scoped policy audited a whole turn: %s", status)
	}
}

func TestRogueAgentConfiguredNeedsAnEndpointToggle(t *testing.T) {
	s := &Service{cache: &policyCache{}}
	for _, tc := range []struct {
		policy types.Policy
		want   bool
	}{
		{types.Policy{ContextSource: string(types.ContextSourceEndpoint)}, false},
		{types.Policy{ContextSource: string(types.ContextSourceAgentic), RogueAgentDetectionEnabled: true}, false},
		{types.Policy{ContextSource: string(types.ContextSourceEndpoint), RogueAgentDetectionEnabled: true}, true},
	} {
		s.cache.policies = []types.Policy{tc.policy}
		if got := s.RogueAgentConfigured(); got != tc.want {
			t.Errorf("%+v: configured=%v", tc.policy, got)
		}
	}
}
