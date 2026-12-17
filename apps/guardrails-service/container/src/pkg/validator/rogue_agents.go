package validator

import (
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/models"
)

// RogueAgentsEnabled uses the same scoped policy snapshot as validation. The
// policy refresher loads that snapshot under the deployment's account.
func (s *Service) RogueAgentsEnabled(requestHeaders, tag string, traceBoundary bool) string {
	s.cache.mu.RLock()
	policies, loaded := s.cache.rogueAgentPolicies, !s.cache.lastFetched.IsZero()
	s.cache.mu.RUnlock()
	if !loaded {
		return "policy_unavailable"
	}
	var candidates []types.Policy
	for _, policy := range policies {
		if policy.ContextSource == "" || policy.ContextSource == string(types.ContextSourceAgentic) {
			candidates = append(candidates, policy)
		}
	}
	if len(candidates) == 0 {
		return "policy_disabled"
	}
	valCtx := s.validationContextFromParams(&models.ValidateRequestParams{
		ContextSource: string(types.ContextSourceAgentic), RequestHeaders: requestHeaders, Tag: tag,
	}, "", "", "", "RogueAgentsEnabled", nil, nil)
	resolved := candidates[:0]
	identityRequired := false
	for _, policy := range candidates {
		if !policy.ApplyToAllServers && (traceBoundary || valCtx.McpServerName == "") {
			continue
		}
		// This caller has a verified deployment account. Hook user and device
		// metadata lacks an authenticated binding on these observation paths.
		if policy.ApplyToDeviceIds != nil || len(policy.UserMetadata) > 0 || policy.SkipEnterpriseAccounts {
			identityRequired = true
			continue
		}
		resolved = append(resolved, policy)
	}
	if len(s.applicablePolicies(resolved, valCtx)) > 0 {
		return "enabled"
	}
	if identityRequired {
		return "policy_identity_unavailable"
	}
	return "policy_out_of_scope"
}
