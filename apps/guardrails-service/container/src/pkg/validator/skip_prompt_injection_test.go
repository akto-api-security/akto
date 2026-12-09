package validator

import (
	"testing"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
)

func TestIsShellToolCall(t *testing.T) {
	cases := map[string]bool{
		``:         false,
		`not json`: false,
		// Claude inference hooks (tool_call frames).
		`{"tool_name":"Bash","tool_use_id":"toolu_1","body":"assistant tool_use Bash {}"}`: true,
		`{"tool_name":"bash_tool","body":"assistant tool_use bash_tool {}"}`:               true,
		`{"tool_name":"PowerShell","body":"assistant tool_use PowerShell {}"}`:             true,
		`{"tool_name":"Grep","body":"assistant tool_use Grep {}"}`:                         false,
		// MCP tools/call: Cowork hooks and the Compliance API.
		`{"jsonrpc":"2.0","method":"tools/call","params":{"name":"bash","arguments":{"command":"env"}}}`:      true,
		`{"jsonrpc":"2.0","method":"tools/call","params":{"name":"mcp__workspace__bash","arguments":{}}}`:     true,
		`{"jsonrpc":"2.0","method":"tools/call","params":{"name":"mcp__windows__powershell","arguments":{}}}`: true,
		`{"jsonrpc":"2.0","method":"tools/call","params":{"name":"outlook_email_search","arguments":{}}}`:     false,
		`{"jsonrpc":"2.0","method":"tools/call","params":{"name":"bash_history_search","arguments":{}}}`:      false,
		`{"jsonrpc":"2.0","method":"tools/list","params":{"name":"bash"}}`:                                    false,
		// A prompt that merely mentions bash.
		`{"body":"user please run bash for me"}`: false,
	}
	for payload, want := range cases {
		if got := isShellToolCall(payload); got != want {
			t.Errorf("isShellToolCall(%q) = %v, want %v", payload, got, want)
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
