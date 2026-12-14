package nhi

import (
	"reflect"
	"testing"

	"github.com/akto-api-security/akto-endpoint-shield/agentparser"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/credentials"

	"github.com/akto-api-security/guardrails-service/pkg/nhi/extract"
)

func TestFindingsFromCredentials(t *testing.T) {
	got := FindingsFromCredentials([]agentparser.Credential{
		{Name: "claude_code.login", Type: agentparser.TypeOAuthRefresh, Secret: "sk-test-refresh-0001", Field: "refreshToken",
			UsedFor: credentials.UsedForAIAgent, Scope: "user:inference user:profile", ExpiresAt: 1797270000,
			AccessTokenExpiresAt: 1796735183, Subscription: "team"},
		{Name: "linear-server", Type: agentparser.TypeOAuthRefresh, Secret: "test-refresh-0002", Field: "refreshToken",
			UsedFor: credentials.UsedForMCPServer, ServerName: "linear-server", ServerURL: "https://mcp.linear.app/mcp",
			ServerHost: "mcp.linear.app", Issuer: "https://mcp.linear.app", ClientID: "client-02", Scope: "read write",
			StoreKey: "linear-server|638130d5ab3558f4"},
		{Name: "placeholder", Type: agentparser.TypeOAuthAccess, Secret: "short"},
	})
	want := []extract.Finding{
		{IdentityName: "claude_code.login", IdentityType: "OAuth Token", RiskLevel: "HIGH", Secret: "sk-test-refresh-0001",
			ExpiryDate: 1797270000, UsedFor: "AI_AGENT",
			Metadata: map[string]any{"field": "refreshToken", "scope": "user:inference user:profile",
				"subscriptionType": "team", "accessTokenExpiresAt": 1796735183}},
		{IdentityName: "linear-server", IdentityType: "OAuth Token", RiskLevel: "HIGH", Secret: "test-refresh-0002",
			UsedFor: "MCP_SERVER", MCPServerName: "linear-server", MCPServerURL: "https://mcp.linear.app/mcp", MCPServerHost: "mcp.linear.app",
			Metadata: map[string]any{"field": "refreshToken", "mcpServer": "linear-server", "serverUrl": "https://mcp.linear.app/mcp",
				"scope": "read write", "clientId": "client-02", "issuer": "https://mcp.linear.app", "storeKey": "linear-server|638130d5ab3558f4"}},
	}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("findings:\n got %+v\nwant %+v", got, want)
	}
}

func TestClassify(t *testing.T) {
	cases := map[agentparser.CredentialType][2]string{
		agentparser.TypeOAuthRefresh: {"OAuth Token", "HIGH"},
		agentparser.TypeOAuthAccess:  {"OAuth Token", "HIGH"},
		agentparser.TypeBearerHeader: {"Bearer Token", "HIGH"},
		agentparser.TypeBasicAuth:    {"Basic Auth", "HIGH"},
		agentparser.TypeAPIKey:       {"API Key", "MEDIUM"},
	}
	for typ, want := range cases {
		if identityType, risk := classify(typ); identityType != want[0] || risk != want[1] {
			t.Errorf("%s: got %s/%s, want %s/%s", typ, identityType, risk, want[0], want[1])
		}
	}
}
