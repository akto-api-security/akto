package validator

import (
	"encoding/json"
	"strings"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/models"
	"go.uber.org/zap"
)

// installerModelHeader carries the model an agent's hook reported for the request
// (Claude Code, Codex, Cursor, Gemini CLI, Copilot, OpenCode, pi; Claude's PreModelSwitch sends to_model).
const installerModelHeader = "x-akto-installer-model"

// requestModel returns the model the request runs on: the installer's model header, else the top-level
// "model" of the request body (inference hooks and provider requests). "" when neither is present.
func requestModel(params *models.ValidateRequestParams, valCtx *mcp.ValidationContext) string {
	for k, v := range valCtx.RequestHeaders {
		if strings.EqualFold(k, installerModelHeader) && strings.TrimSpace(v) != "" {
			return strings.TrimSpace(v)
		}
	}
	payload := strings.TrimSpace(params.RequestPayload)
	if !strings.HasPrefix(payload, "{") || !strings.Contains(payload, `"model"`) {
		return ""
	}
	var body struct {
		Model json.RawMessage `json:"model"`
	}
	if err := json.Unmarshal([]byte(payload), &body); err != nil || len(body.Model) == 0 {
		return ""
	}
	var model string
	if err := json.Unmarshal(body.Model, &model); err != nil {
		return "" // not a string (e.g. an object in some tool payload)
	}
	return strings.TrimSpace(model)
}

// checkBlockedModel evaluates the request's model against cached model rules.
// Returns a block ValidationResult on a match, or nil to allow.
func (s *Service) checkBlockedModel(params *models.ValidateRequestParams, valCtx *mcp.ValidationContext, payloadToValidate, sessionID, requestID string, policies []types.Policy) *mcp.ValidationResult {
	model, policyName, matchedPattern, ok := s.matchBlockedModel(params, valCtx, policies)
	if !ok {
		return nil
	}
	s.logger.Warn("ValidateRequest - blocking request via blocked-model policy",
		zap.String("path", params.Path),
		zap.String("model", model),
		zap.String("pattern", matchedPattern),
		zap.String("policy", policyName),
		zap.String("sessionID", sessionID),
		zap.String("requestID", requestID))
	behaviour := behaviourForPolicy(policies, policyName)
	return s.reportAndBlock(params, valCtx, payloadToValidate, sessionID, requestID,
		blockedModelMetadata(policyName, model, matchedPattern, behaviour), behaviour)
}

// matchBlockedModel returns the request's model and the policy and pattern of the first model rule,
// among the given policies, that blocks it.
func (s *Service) matchBlockedModel(params *models.ValidateRequestParams, valCtx *mcp.ValidationContext, policies []types.Policy) (model, policyName, matchedPattern string, ok bool) {
	s.cache.mu.RLock()
	allRules := s.cache.blockedModels
	s.cache.mu.RUnlock()
	if len(allRules) == 0 || len(policies) == 0 {
		return "", "", "", false
	}

	// Narrow to rules from policies applicable to this request.
	activePolicyNames := make(map[string]struct{}, len(policies))
	for _, p := range policies {
		activePolicyNames[p.Info.Name] = struct{}{}
	}
	var scoped []mcp.BlockedModelRule
	for _, r := range allRules {
		if _, ok := activePolicyNames[r.PolicyName]; ok {
			scoped = append(scoped, r)
		}
	}
	if len(scoped) == 0 {
		return "", "", "", false
	}

	model = requestModel(params, valCtx)
	s.logger.Info("[BLOCKED_MODEL] running blocked-model check",
		zap.String("model", model),
		zap.String("normalized", mcp.NormalizeModelID(model)),
		zap.String("contextSource", params.ContextSource),
		zap.Int("ruleCount", len(scoped)),
		zap.Strings("patterns", mcp.BlockedModelPatterns(scoped)))

	policyName, matchedPattern, ok = mcp.CheckBlockedModel(model, params.ContextSource, scoped)
	return model, policyName, matchedPattern, ok
}

// blockedModelMetadata is worded to match the behaviour, like blockedHostMetadata.
func blockedModelMetadata(policyName, model, matchedPattern, behaviour string) types.ThreatMetadata {
	verb := "Request blocked"
	if isAlertBehaviour(behaviour) {
		verb = "Request alerted"
	}
	detail := "matches blocked model pattern " + matchedPattern
	if matchedPattern == "model not in allow-list" {
		detail = "is not in the allowed models"
	}
	return types.ThreatMetadata{
		PolicyName:   policyName,
		RuleViolated: "BlockedModel",
		Severity:     "HIGH",
		Reason:       verb + " by guardrail policy (model " + model + " " + detail + ")",
	}
}
