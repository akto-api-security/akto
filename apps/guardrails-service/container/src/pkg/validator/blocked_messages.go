package validator

import (
	"context"
	"encoding/json"
	"strings"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
)

// Snapshot the preceding turn before a concurrent user request can replace it.
// Tool arguments and agent responses must never become the next user prompt.
func (s *Service) preparePrompt(vc *mcp.ValidationContext, raw string, track bool) {
	if s.messages == nil {
		return
	}
	vc.IsToolCall = toolRequest(vc.Endpoint, raw)
	if s.sessionMgr == nil || vc.SessionID == "" || vc.AktoAccountID == "" {
		return
	}
	if vc.IsToolCall {
		vc.PreviousUserPrompt = s.sessionMgr.GetLastUserPrompt(vc.SessionID, vc.AktoAccountID)
	} else if track {
		s.sessionMgr.SetLastUserPrompt(vc.SessionID, vc.AktoAccountID, messageText(vc.RequestPayload, false))
	}
}

func toolRequest(path, raw string) bool {
	if isToolCallPath(path) {
		return true
	}
	var tool toolCallPayload
	return json.Unmarshal([]byte(raw), &tool) == nil && (tool.Method == "tools/call" || tool.ToolName != "")
}

// Start a localization deadline for paths without a scanner deadline.
func (s *Service) applyBlockedMessageWithBudget(ctx context.Context, result *mcp.ValidationResult, policies []types.Policy, vc *mcp.ValidationContext, payload string, response bool) {
	ctx, cancel := s.withValidationDeadline(ctx)
	defer cancel()
	s.applyBlockedMessage(ctx, result, policies, vc, payload, response)
}

func (s *Service) applyBlockedMessage(ctx context.Context, result *mcp.ValidationResult, policies []types.Policy, vc *mcp.ValidationContext, payload string, response bool) {
	if s.messages == nil || result.Allowed || mcp.ParseBehaviour(result.Behaviour) != mcp.BehaviourBlock {
		return
	}
	var text string
	if !vc.IsToolCall {
		text = messageText(payload, response)
	}
	s.messages.Apply(ctx, result, policies, vc, text)
}

// Extract chat text only. The gateway handles tool arguments separately.
func messageText(raw string, response bool) string {
	raw = strings.TrimSpace(raw)
	if raw == "" || raw[0] != '{' && raw[0] != '[' {
		return raw
	}
	type message struct {
		Role    string
		Content any
	}
	type envelope struct {
		Text, Prompt, Body, Response string
		Messages                     []message
		Choices                      []struct{ Message message }
		RequestBody                  string `json:"request_body"`
		ResponseBody                 string `json:"response_body"`
	}
	var body envelope
	if json.Unmarshal([]byte(raw), &body) != nil {
		return ""
	}
	nested := body.RequestBody
	if response {
		nested = body.ResponseBody
	}
	if nested != "" {
		body = envelope{}
		if json.Unmarshal([]byte(nested), &body) != nil {
			return ""
		}
	}
	if body.Text != "" {
		return body.Text
	}
	if response {
		if len(body.Choices) > 0 {
			text, _ := coerceValueToString(body.Choices[0].Message.Content)
			return text
		}
		return body.Response
	}
	for i := len(body.Messages) - 1; i >= 0; i-- {
		if body.Messages[i].Role == "user" {
			text, _ := coerceValueToString(body.Messages[i].Content)
			return text
		}
	}
	if body.Prompt != "" {
		return body.Prompt
	}
	return body.Body
}
