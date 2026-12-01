package validator

import (
	"encoding/json"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
)

// requestMetadata is the part of ValidateRequestParams.Metadata (a JSON object) read here.
type requestMetadata struct {
	// SkipPromptInjection is set by data-ingestion on the agent's own shell tool calls: the agent
	// writes those commands itself, so the prompt-injection detector only adds noise there.
	SkipPromptInjection bool `json:"skip_prompt_injection"`
}

func skipsPromptInjection(metadata string) bool {
	if metadata == "" {
		return false
	}
	var m requestMetadata
	return json.Unmarshal([]byte(metadata), &m) == nil && m.SkipPromptInjection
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
