package validator

import (
	"sort"

	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/models"
)

const maxRogueAgentInstructionBytes = 8 * 1024

type rogueAgentPolicy struct {
	types.Policy
	prompt string
}

// RogueAgentInstructions uses the same scoped policy snapshot as validation. The
// policy refresher loads that snapshot under the deployment's account.
func (s *Service) RogueAgentInstructions(requestHeaders, tag string, traceBoundary bool) (string, []string) {
	s.cache.mu.RLock()
	policies, loaded := s.cache.rogueAgentPolicies, !s.cache.lastFetched.IsZero()
	s.cache.mu.RUnlock()
	if !loaded {
		return "policy_unavailable", nil
	}
	var candidates []rogueAgentPolicy
	for _, policy := range policies {
		// Detection watches endpoint hooks, so only endpoint policies apply.
		if policy.ContextSource == string(types.ContextSourceEndpoint) {
			candidates = append(candidates, policy)
		}
	}
	if len(candidates) == 0 {
		return "policy_disabled", nil
	}
	valCtx := s.validationContextFromParams(&models.ValidateRequestParams{
		ContextSource: string(types.ContextSourceEndpoint), RequestHeaders: requestHeaders, Tag: tag,
	}, "", "", "", "RogueAgentInstructions", nil, nil)
	identityRequired := false
	matched := false
	totalBytes := 0
	var instructions []string
	seen := make(map[string]struct{})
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
		if len(s.applicablePolicies([]types.Policy{policy.Policy}, valCtx)) == 0 {
			continue
		}
		matched = true
		if _, duplicate := seen[policy.prompt]; policy.prompt == "" || duplicate {
			continue
		}
		totalBytes += len(policy.prompt)
		if totalBytes > maxRogueAgentInstructionBytes {
			return "policy_instructions_too_large", nil
		}
		seen[policy.prompt] = struct{}{}
		instructions = append(instructions, policy.prompt)
	}
	if matched {
		sort.Strings(instructions)
		return "enabled", instructions
	}
	if identityRequired {
		return "policy_identity_unavailable", nil
	}
	return "policy_out_of_scope", nil
}
