package nhi

import (
	"github.com/akto-api-security/akto-endpoint-shield/agentparser"

	"github.com/akto-api-security/guardrails-service/pkg/nhi/extract"
)

// FindingsFromCredentials maps the shared agentparser's credentials to the findings the publisher
// takes, classifying them for NHI. It is the only place the two shapes meet; once every source is
// parsed by agentparser, the publisher takes agentparser.Credential directly.
func FindingsFromCredentials(creds []agentparser.Credential) []extract.Finding {
	var out []extract.Finding
	for _, c := range creds {
		if !c.NotRead && !extract.IsLikelyCredentialValue(c.Secret) {
			continue
		}
		meta := map[string]any{"field": c.Field}
		if c.NotRead {
			meta["secretNotRead"] = true
		}
		for k, v := range map[string]string{
			"mcpServer": c.ServerName, "serverUrl": c.ServerURL, "scope": c.Scope, "clientId": c.ClientID,
			"issuer": c.Issuer, "storeKey": c.StoreKey, "subscriptionType": c.Subscription,
		} {
			if v != "" {
				meta[k] = v
			}
		}
		if c.AccessTokenExpiresAt > 0 {
			meta["accessTokenExpiresAt"] = int(c.AccessTokenExpiresAt)
		}
		identityType, risk := classify(c.Type)
		out = append(out, extract.Finding{
			IdentityName:  c.Name,
			IdentityType:  identityType,
			RiskLevel:     risk,
			Secret:        c.Secret,
			SecretNotRead: c.NotRead,
			ExpiryDate:    int(c.ExpiresAt),
			Metadata:      meta,
			MCPServerName: c.ServerName,
			MCPServerURL:  c.ServerURL,
			MCPServerHost: c.ServerHost,
			UsedFor:       string(c.UsedFor),
		})
	}
	return out
}

// classify gives a credential's NHI identity type label and risk level.
func classify(t agentparser.CredentialType) (identityType, risk string) {
	switch t {
	case agentparser.TypeOAuthRefresh, agentparser.TypeOAuthAccess:
		return "OAuth Token", "HIGH"
	case agentparser.TypeBearerHeader:
		return "Bearer Token", "HIGH"
	case agentparser.TypeBasicAuth:
		return "Basic Auth", "HIGH"
	default:
		return "API Key", "MEDIUM"
	}
}
