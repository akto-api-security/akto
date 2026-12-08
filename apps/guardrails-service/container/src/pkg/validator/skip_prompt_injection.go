package validator

import (
	"encoding/json"
	"strings"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
)

// toolCallPayload is the part of a request payload that names the tool being called: Claude
// inference hooks send {"tool_name": ...}; MCP traffic (Cowork hooks, the Compliance API) sends a
// JSON-RPC tools/call with params.name.
type toolCallPayload struct {
	ToolName string `json:"tool_name"`
	Method   string `json:"method"`
	Params   struct {
		Name string `json:"name"`
	} `json:"params"`
}

// isShellToolCall reports whether the request is the agent's own shell: Claude Code's Bash or
// PowerShell (its shell on Windows), the Claude app's bash_tool, or Cowork's sandbox bash
// (mcp__workspace__bash, or "bash" over MCP). The agent writes these commands itself, so they
// cannot carry an injection it has not already read, and that text was judged when it arrived (as
// a tool result or user turn). Their credential lookups read as injection to the prompt-injection
// detector.
func isShellToolCall(payload string) bool {
	var p toolCallPayload
	if json.Unmarshal([]byte(payload), &p) != nil {
		return false
	}
	name := p.ToolName
	if p.Method == "tools/call" {
		name = p.Params.Name
	}
	name = strings.ToLower(name)
	return name == "bash" || name == "bash_tool" || strings.HasSuffix(name, "__bash") ||
		name == "powershell" || strings.HasSuffix(name, "__powershell")
}

// withoutPromptInjection returns the policies with their request-side prompt-attack rule removed,
// leaving every other rule in place. The input (the cached policies) is not modified.
func withoutPromptInjection(policies []types.Policy) []types.Policy {
	out := make([]types.Policy, len(policies))
	for i, p := range policies {
		rules := make([]types.FilterRule, 0, len(p.Filters.RequestPayload))
		for _, r := range p.Filters.RequestPayload {
			if r.Type != mcp.FilterTypePromptAttacks {
				rules = append(rules, r)
			}
		}
		p.Filters.RequestPayload = rules
		out[i] = p
	}
	return out
}
