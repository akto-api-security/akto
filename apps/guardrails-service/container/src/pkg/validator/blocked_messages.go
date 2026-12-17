package validator

import (
	"encoding/json"
	"strconv"
	"strings"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
)

type blockedMessagePolicyKey struct {
	name          string
	contextSource string
}

type blockedMessageByHeader struct {
	HeaderName string `json:"headerName"`
	Overrides  []struct {
		HeaderValue string `json:"headerValue"`
		Message     string `json:"message"`
	} `json:"overrides"`
}

type policyBlockedMessages map[blockedMessagePolicyKey]*blockedMessageByHeader

func (messages policyBlockedMessages) add(policy types.Policy, raw json.RawMessage) {
	key := blockedMessagePolicyKey{policy.ActualPolicyID, policy.ContextSource}
	var config *blockedMessageByHeader
	// Record every active policy. If two policies share an identity, their
	// result metadata cannot tell us which message configuration belongs to the block.
	if _, exists := messages[key]; !exists && len(raw) != 0 {
		if err := json.Unmarshal(raw, &config); err != nil {
			config = nil
		}
	}
	messages[key] = config
}

func (s *Service) applyBlockedMessage(result *mcp.ValidationResult, policies []types.Policy, headers map[string]string) {
	policyName := result.Metadata.PolicyName
	if result.Allowed || !mcp.ParseBehaviour(result.Behaviour).Enforces() || policyName == "" || policyName == mcp.AuditPolicyCategory {
		return
	}

	var matched *types.Policy
	for i := range policies {
		if policies[i].ActualPolicyID == policyName {
			if matched != nil {
				return
			}
			matched = &policies[i]
		}
	}
	if matched == nil {
		return
	}
	s.cache.mu.RLock()
	config := s.cache.blockedMessages[blockedMessagePolicyKey{policyName, matched.ContextSource}]
	s.cache.mu.RUnlock()
	if config == nil || strings.TrimSpace(config.HeaderName) == "" || len(config.Overrides) == 0 {
		return
	}
	if message := config.messageFor(headers); message != "" {
		result.Reason = message
		// Threat reporting already received the original detector reason.
		result.Metadata.Reason = message
	} else if matched.BlockedMessage != "" {
		result.Reason = matched.BlockedMessage
	}
}

func (config *blockedMessageByHeader) messageFor(headers map[string]string) string {
	name := strings.TrimSpace(config.HeaderName)
	var value string
	found := false
	for key, candidate := range headers {
		if strings.EqualFold(key, name) {
			candidate = strings.TrimSpace(candidate)
			if found && candidate != value {
				return ""
			}
			value, found = candidate, true
		}
	}
	if !found || value == "" {
		return ""
	}
	if strings.EqualFold(name, "Accept-Language") && strings.Contains(value, ";") {
		return config.weightedLanguageMessage(value)
	}
	if message := config.exactMessage(value); message != "" {
		return message
	}
	if hasQualityParameter(value) {
		if message := config.weightedLanguageMessage(value); message != "" {
			return message
		}
	}
	for part := range strings.SplitSeq(value, ",") {
		if part = strings.TrimSpace(part); part != "" && part != value {
			if message := config.exactMessage(part); message != "" {
				return message
			}
		}
	}
	return ""
}

func hasQualityParameter(value string) bool {
	for item := range strings.SplitSeq(value, ",") {
		_, parameter, _ := strings.Cut(item, ";")
		name, _, hasValue := strings.Cut(parameter, "=")
		if hasValue && strings.EqualFold(strings.TrimSpace(name), "q") {
			return true
		}
	}
	return false
}

func (config *blockedMessageByHeader) weightedLanguageMessage(value string) string {
	var message string
	var bestWeight float64
	for item := range strings.SplitSeq(value, ",") {
		item = strings.TrimSpace(item)
		if item == "" {
			continue
		}
		label, parameter, weighted := strings.Cut(item, ";")
		label = strings.TrimSpace(label)
		if label == "" {
			return ""
		}
		weight := 1.0
		if weighted {
			name, rawWeight, ok := strings.Cut(parameter, "=")
			if !ok || !strings.EqualFold(strings.TrimSpace(name), "q") {
				return ""
			}
			var err error
			weight, err = strconv.ParseFloat(strings.TrimSpace(rawWeight), 64)
			if err != nil || !(weight >= 0 && weight <= 1) {
				return ""
			}
		}
		if weight <= bestWeight {
			continue
		}
		for _, override := range config.Overrides {
			if strings.EqualFold(strings.TrimSpace(override.HeaderValue), label) && strings.TrimSpace(override.Message) != "" {
				message, bestWeight = override.Message, weight
				break
			}
		}
	}
	return message
}

func (config *blockedMessageByHeader) exactMessage(value string) string {
	for _, override := range config.Overrides {
		if strings.TrimSpace(override.HeaderValue) == value && strings.TrimSpace(override.Message) != "" {
			return override.Message
		}
	}
	return ""
}
