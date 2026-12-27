package validator

import (
	"slices"
	"sort"
	"strings"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/models"
	"github.com/akto-api-security/guardrails-service/pkg/drift"
)

const maxRogueAgentInstructionBytes = 8 * 1024

// RogueAgentScope says which event the policies are resolved for.
type RogueAgentScope int

const (
	// RogueAgentCall is a tool call: server targeting applies to the server it names.
	RogueAgentCall RogueAgentScope = iota
	// RogueAgentTurnEnd spans many calls, so only all-server policies apply.
	RogueAgentTurnEnd
	// RogueAgentCapture saves a prompt or reply before any server is known, so a
	// server-scoped policy still has its task when the call arrives.
	RogueAgentCapture
)

// RogueAgentConfigured reports whether any policy has rogue-agent detection on.
func (s *Service) RogueAgentConfigured() bool {
	candidates, _ := s.rogueAgentCandidates()
	return len(candidates) > 0
}

// Detection watches endpoint hooks, so only endpoint policies with the toggle on count.
func (s *Service) rogueAgentCandidates() (candidates []types.Policy, loaded bool) {
	s.cache.mu.RLock()
	defer s.cache.mu.RUnlock()
	for _, policy := range s.cache.policies {
		if policy.RogueAgentDetectionEnabled && policy.ContextSource == string(types.ContextSourceEndpoint) {
			candidates = append(candidates, policy)
		}
	}
	return candidates, !s.cache.lastFetched.IsZero()
}

// RogueAgentPolicies uses the same scoped policy snapshot as validation. It returns at most one
// group of policies that stop a call, followed by at most one group that only alerts.
func (s *Service) RogueAgentPolicies(requestHeaders, tag string, scope RogueAgentScope) (string, []drift.PolicyGroup) {
	candidates, loaded := s.rogueAgentCandidates()
	if !loaded {
		return "policy_unavailable", nil
	}
	if len(candidates) == 0 {
		return "policy_disabled", nil
	}
	valCtx := s.validationContextFromParams(&models.ValidateRequestParams{
		ContextSource: string(types.ContextSourceEndpoint), RequestHeaders: requestHeaders, Tag: tag,
	}, "", "", "", "RogueAgentPolicies", nil, nil)
	identityRequired := false
	totalBytes := 0
	var enforcing, alerting []types.Policy
	seen := make(map[string]struct{})
	for _, policy := range candidates {
		if scope != RogueAgentCapture && !policy.ApplyToAllServers &&
			(scope == RogueAgentTurnEnd || valCtx.McpServerName == "") {
			continue
		}
		// This caller has a verified deployment account. Hook user and device
		// metadata lacks an authenticated binding on these observation paths.
		if policy.ApplyToDeviceIds != nil || len(policy.UserMetadata) > 0 || policy.SkipEnterpriseAccounts {
			identityRequired = true
			continue
		}
		if scope != RogueAgentCapture && len(s.applicablePolicies([]types.Policy{policy}, valCtx)) == 0 {
			continue
		}
		if mcp.ParseBehaviour(policy.Behaviour) == mcp.BehaviourAlert {
			alerting = append(alerting, policy)
		} else {
			enforcing = append(enforcing, policy)
		}
		prompt := strings.TrimSpace(policy.RogueAgentDetectionPrompt)
		if _, duplicate := seen[prompt]; prompt != "" && !duplicate {
			seen[prompt] = struct{}{}
			totalBytes += len(prompt)
		}
	}
	if totalBytes > maxRogueAgentInstructionBytes {
		return "policy_instructions_too_large", nil
	}
	var groups []drift.PolicyGroup
	for _, members := range [][]types.Policy{enforcing, alerting} {
		if len(members) > 0 {
			groups = append(groups, rogueAgentGroup(members))
		}
	}
	if len(groups) > 0 {
		return "enabled", groups
	}
	if identityRequired {
		return "policy_identity_unavailable", nil
	}
	return "policy_out_of_scope", nil
}

// rogueAgentGroup merges policies into one question, answered under the strictest of them.
func rogueAgentGroup(members []types.Policy) drift.PolicyGroup {
	sort.Slice(members, func(i, j int) bool {
		a, b := mcp.ParseBehaviour(members[i].Behaviour).Rank(), mcp.ParseBehaviour(members[j].Behaviour).Rank()
		if a != b {
			return a > b
		}
		return members[i].Info.Name < members[j].Info.Name
	})
	first := members[0]
	group := drift.PolicyGroup{Name: first.Info.Name, Severity: first.Severity,
		Behaviour: string(mcp.ParseBehaviour(behaviourForPolicy(members[:1], first.Info.Name)))}
	for _, member := range members {
		prompt := strings.TrimSpace(member.RogueAgentDetectionPrompt)
		if prompt != "" && !slices.Contains(group.Instructions, prompt) {
			group.Instructions = append(group.Instructions, prompt)
		}
	}
	sort.Strings(group.Instructions)
	return group
}

// SkipsPath reports whether GUARDRAILS_SKIP_PATHS turns every rule off for this request.
func (s *Service) SkipsPath(requestHeaders, path string) bool {
	return s.skipPaths.enabled() && s.skipPaths.shouldSkip(hostFromRequestHeaders(requestHeaders), path)
}
