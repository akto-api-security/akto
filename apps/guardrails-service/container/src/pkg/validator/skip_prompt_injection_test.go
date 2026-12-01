package validator

import (
	"testing"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
)

func TestSkipsPromptInjection(t *testing.T) {
	cases := map[string]bool{
		``:         false,
		`not json`: false,
		`{"event_type":"tool_call","tool_name":"Read"}`:                              false,
		`{"skip_prompt_injection":false}`:                                            false,
		`{"event_type":"tool_call","tool_name":"Bash","skip_prompt_injection":true}`: true,
	}
	for metadata, want := range cases {
		if got := skipsPromptInjection(metadata); got != want {
			t.Errorf("skipsPromptInjection(%q) = %v, want %v", metadata, got, want)
		}
	}
}

func TestWithoutPromptInjectionKeepsOtherRulesAndCache(t *testing.T) {
	cached := []types.Policy{{
		ID: "p1",
		Filters: types.PolicyFilters{
			RequestPayload: []types.FilterRule{
				{Type: mcp.FilterTypePromptAttacks},
				{Type: mcp.FilterTypeSecretsDetection},
				{Type: mcp.FilterTypePII, Pattern: "email"},
			},
			ResponsePayload: []types.FilterRule{{Type: mcp.FilterTypePromptAttacks}},
		},
	}}

	got := withoutPromptInjection(cached)

	if n := len(got[0].Filters.RequestPayload); n != 2 {
		t.Fatalf("request rules = %d, want 2", n)
	}
	for _, r := range got[0].Filters.RequestPayload {
		if r.Type == mcp.FilterTypePromptAttacks {
			t.Fatalf("prompt-attack rule still present")
		}
	}
	if len(got[0].Filters.ResponsePayload) != 1 {
		t.Fatalf("response rules changed")
	}
	if len(cached[0].Filters.RequestPayload) != 3 || cached[0].Filters.RequestPayload[0].Type != mcp.FilterTypePromptAttacks {
		t.Fatalf("cached policies were modified")
	}
}
