package endpointshield

import (
	"strings"

	"github.com/akto-api-security/akto-endpoint-shield/mcp/credentials"

	"github.com/akto-api-security/guardrails-service/pkg/dbabstractor"
	"github.com/akto-api-security/guardrails-service/pkg/nhi/extract"
)

// agentRoleTargets maps an agent rule's (agent, role), which the shield copies onto its results, to
// the parser. Agent rules are the per-agent paths from tests-library (Settings > File Inspection);
// the shield reads them, so they are not registered here. A role without an entry is not parsed yet.
// A role with no Extractor is parsed by the shield's shared agentparser (agents.Supports).
// Agent keys are the shield's client types (as in discovery), matched ignoring case.
var agentRoleTargets = map[string]map[string]Target{
	"claude-cli-user": {
		"agent_login":     {SourceType: "claude_login"},
		"mcp_credentials": {SourceType: "claude_credentials"},
		"mcp_config":      {SourceType: "mcp_config", Extractor: extract.ClaudeCodeConfig},
	},
	"codex-cli": {
		"agent_login":     {SourceType: "codex_auth"},
		"mcp_config":      {SourceType: "mcp_config"},
		"mcp_credentials": {SourceType: "codex_mcp_credentials"},
	},
	"Cursor CLI": {
		"mcp_config": {SourceType: "mcp_config", AgentType: "CODE_EDITOR", Extractor: extract.MCPConfig},
	},
}

// roleUsedFor is each role's default; a parser that knows better sets it per credential.
var roleUsedFor = map[string]credentials.UsedFor{
	"agent_login":     credentials.UsedForAIAgent,
	"mcp_credentials": credentials.UsedForMCPServer,
	"mcp_config":      credentials.UsedForMCPServer,
}

// agentTarget returns the parser for an agent-rule result (all matches of one rule share its role).
func agentTarget(r dbabstractor.FileInspectionResult) (Target, bool) {
	if len(r.Matches) == 0 {
		return Target{}, false
	}
	for agent, roles := range agentRoleTargets {
		if !strings.EqualFold(agent, r.Agent) {
			continue
		}
		t, ok := roles[strings.ToLower(r.Matches[0].Role)]
		if !ok {
			return Target{}, false
		}
		t.AgentName = r.Agent
		t.ClientType = r.Agent
		t.UsedFor = roleUsedFor[strings.ToLower(r.Matches[0].Role)]
		return t, true
	}
	return Target{}, false
}
