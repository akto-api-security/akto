package validator

import (
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"go.uber.org/zap"
)

func TestRogueAgentToggleRequiresAnApplicablePolicy(t *testing.T) {
	policy := types.Policy{Info: types.PolicyInfo{Name: "jira-policy"}, ContextSource: "ENDPOINT",
		SelectedMcpServers: map[string]struct{}{"jira.example.com": {}}}
	s := Service{logger: zap.NewNop(), cache: &policyCache{
		rogueAgentPolicies: []rogueAgentPolicy{{Policy: policy}},
	}}
	if got, _ := s.RogueAgentInstructions("", "", false); got != "policy_unavailable" {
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
		if got, _ := s.RogueAgentInstructions(tc.headers, "", tc.boundary); got != tc.status {
			t.Errorf("headers %q boundary=%t: got %s want %s", tc.headers, tc.boundary, got, tc.status)
		}
	}
	s.cache.rogueAgentPolicies[0].ApplyToAllServers = true
	if got, _ := s.RogueAgentInstructions("", "", true); got != "enabled" {
		t.Fatalf("all-server boundary was not eligible: %s", got)
	}
	s.cache.rogueAgentPolicies[0].SkipEnterpriseAccounts = true
	if got, _ := s.RogueAgentInstructions("", "", true); got != "policy_identity_unavailable" {
		t.Fatalf("unverified hook identity applied a targeted policy: %s", got)
	}
	s.cache.rogueAgentPolicies = nil
	if got, _ := s.RogueAgentInstructions("", "", false); got != "policy_disabled" {
		t.Fatalf("absent toggle enabled detection: %s", got)
	}
}

func TestRogueAgentInstructionsFollowEachPolicyScope(t *testing.T) {
	scoped := types.Policy{Info: types.PolicyInfo{Name: "same-name"}, ContextSource: "ENDPOINT",
		SelectedMcpServers: map[string]struct{}{"jira.example.com": {}}}
	global := types.Policy{Info: scoped.Info, ContextSource: "ENDPOINT", ApplyToAllServers: true}
	s := Service{logger: zap.NewNop(), cache: &policyCache{
		lastFetched: time.Now(),
		rogueAgentPolicies: []rogueAgentPolicy{
			{Policy: scoped, prompt: "Require approval for Jira writes."},
			{Policy: global, prompt: "Flag credential reads."},
			{Policy: global, prompt: "Flag credential reads."},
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
		status, instructions := s.RogueAgentInstructions(headers, "", tc.boundary)
		if status != "enabled" || !slices.Equal(instructions, tc.want) {
			t.Fatalf("boundary=%t: status=%s instructions=%q", tc.boundary, status, instructions)
		}
	}
	s.cache.rogueAgentPolicies[0].prompt = strings.Repeat("é", maxRogueAgentInstructionBytes/2)
	if status, instructions := s.RogueAgentInstructions(headers, "", false); status != "policy_instructions_too_large" || len(instructions) != 0 {
		t.Fatalf("over-budget policy instructions: status=%s count=%d", status, len(instructions))
	}
}

func TestRogueAgentDetectionReadsEndpointPoliciesOnly(t *testing.T) {
	for source, want := range map[string]string{"ENDPOINT": "enabled", "AGENTIC": "policy_disabled", "": "policy_disabled"} {
		s := Service{logger: zap.NewNop(), cache: &policyCache{
			lastFetched:        time.Now(),
			rogueAgentPolicies: []rogueAgentPolicy{{Policy: types.Policy{ContextSource: source, ApplyToAllServers: true}}},
		}}
		if got, _ := s.RogueAgentInstructions("", "", true); got != want {
			t.Errorf("context source %q: got %s want %s", source, got, want)
		}
	}
}
