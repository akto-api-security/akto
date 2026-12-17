package validator

import (
	"testing"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"go.uber.org/zap"
)

func TestRogueAgentToggleRequiresAnApplicablePolicy(t *testing.T) {
	policy := types.Policy{Info: types.PolicyInfo{Name: "jira-policy"}, ContextSource: "AGENTIC",
		SelectedMcpServers: map[string]struct{}{"jira.example.com": {}}}
	s := Service{logger: zap.NewNop(), cache: &policyCache{
		rogueAgentPolicies: []types.Policy{policy},
	}}
	if got := s.RogueAgentsEnabled("", "", false); got != "policy_unavailable" {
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
		if got := s.RogueAgentsEnabled(tc.headers, "", tc.boundary); got != tc.status {
			t.Errorf("headers %q boundary=%t: got %s want %s", tc.headers, tc.boundary, got, tc.status)
		}
	}
	s.cache.rogueAgentPolicies[0].ApplyToAllServers = true
	if got := s.RogueAgentsEnabled("", "", true); got != "enabled" {
		t.Fatalf("all-server boundary was not eligible: %s", got)
	}
	s.cache.rogueAgentPolicies[0].SkipEnterpriseAccounts = true
	if got := s.RogueAgentsEnabled("", "", true); got != "policy_identity_unavailable" {
		t.Fatalf("unverified hook identity applied a targeted policy: %s", got)
	}
	s.cache.rogueAgentPolicies = nil
	if got := s.RogueAgentsEnabled("", "", false); got != "policy_disabled" {
		t.Fatalf("absent toggle enabled detection: %s", got)
	}
}
