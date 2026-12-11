package endpointshield

import (
	"testing"

	"go.uber.org/zap"

	"github.com/akto-api-security/guardrails-service/pkg/dbabstractor"
	"github.com/akto-api-security/guardrails-service/pkg/nhi/extract"
)

const testHome = "/Users/tester"

func testSource() *Source {
	return &Source{logger: zap.NewNop(), logins: map[string]string{}}
}

func agentResult(agent, role string) dbabstractor.FileInspectionResult {
	return dbabstractor.FileInspectionResult{Agent: agent, DeviceID: "device-1", UserHome: testHome,
		Matches: []dbabstractor.FileInspectionMatch{{Role: role}}}
}

func extractFor(t *testing.T, s *Source, agent, role, path, content string) []extract.Finding {
	t.Helper()
	r := agentResult(agent, role)
	r.Matches[0].Path = path
	target, ok := agentTarget(r)
	if !ok {
		t.Fatalf("no target for %s/%s", agent, role)
	}
	return s.extract(r, target, r.Matches[0], []byte(content), testHome)
}

// The Claude login sets the owner of the Claude credentials on the same device and home.
func TestExtractClaudeViaAgentParser(t *testing.T) {
	s := testSource()
	if f := extractFor(t, s, "claude-cli-user", "agent_login", "/Users/tester/.claude.json",
		`{"oauthAccount": {"emailAddress": "owner@example.com"}}`); len(f) != 0 {
		t.Errorf("login file produced findings: %+v", f)
	}
	if got := s.login("device-1", testHome, "claude-cli-user"); got != "owner@example.com" {
		t.Errorf("owner = %q", got)
	}

	findings := extractFor(t, s, "claude-cli-user", "mcp_credentials", "keychain:Claude Code-credentials", `{
		"claudeAiOauth": {"accessToken": "sk-test-access-0001", "refreshToken": "sk-test-refresh-0001"},
		"mcpOAuth": {"linear-server|6381": {"serverName": "linear-server", "serverUrl": "https://mcp.linear.app/mcp",
			"accessToken": "test-access-0002", "refreshToken": "test-refresh-0002"},
			"atlassian|65c6": {"serverName": "atlassian", "accessToken": ""}}}`)
	names := map[string]string{}
	for _, f := range findings {
		names[f.IdentityName] = f.UsedFor
	}
	if len(findings) != 2 || names["claude_code.login"] != "AI_AGENT" || names["linear-server"] != "MCP_SERVER" {
		t.Errorf("findings = %+v", findings)
	}

	if f := extractFor(t, s, "claude-cli-user", "mcp_credentials", "keychain:Claude Code-credentials", `not json`); f != nil {
		t.Errorf("malformed content produced findings: %+v", f)
	}
}

// Roles without an agentparser parser still use their target's extractor.
func TestExtractFallsBackToTargetExtractor(t *testing.T) {
	findings := extractFor(t, testSource(), "Cursor CLI", "mcp_config", "/Users/tester/.cursor/mcp.json",
		`{"mcpServers": {"github": {"command": "npx", "env": {"GITHUB_TOKEN": "ghp_test0000000000000001"}}}}`)
	if len(findings) != 1 || findings[0].IdentityName != "github.GITHUB_TOKEN" {
		t.Errorf("findings = %+v", findings)
	}
}

func TestLoginsFirst(t *testing.T) {
	creds := agentResult("claude-cli-user", "mcp_credentials")
	login := agentResult("claude-cli-user", "agent_login")
	legacy := dbabstractor.FileInspectionResult{RuleID: "rule-1"}
	got := testSource().loginsFirst([]dbabstractor.FileInspectionResult{creds, legacy, login})
	if !isLogin(got[0]) || isLogin(got[1]) || isLogin(got[2]) {
		t.Errorf("login not first: %+v", got)
	}
}
