package validator

import (
	"cmp"
	"context"
	"encoding/json"
	"slices"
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
	body, ok := parseChat(raw, response)
	if !ok || !response || body.Text != "" {
		return body.userText(false)
	}
	if len(body.Choices) > 0 {
		text, _ := coerceValueToString(body.Choices[0].Message.Content)
		return text
	}
	return body.Response
}

type chatMessage struct {
	Role, Type string
	Content    any
}

func (m chatMessage) fromUser() bool {
	role := cmp.Or(m.Role, m.Type)
	return role == "user" || role == "human"
}

// text joins the text parts only: a user message can also carry tool results and images.
func (m chatMessage) text() string {
	parts, ok := m.Content.([]any)
	if !ok {
		text, _ := m.Content.(string)
		return text
	}
	parts = slices.DeleteFunc(slices.Clone(parts), func(part any) bool {
		fields, _ := part.(map[string]any)
		kind, typed := fields["type"]
		return typed && kind != "text" && kind != "input_text"
	})
	text, _ := coerceValueToString(parts)
	return text
}

type chatEnvelope struct {
	Text, Prompt, Response string
	Messages               []chatMessage
	Choices                []struct{ Message chatMessage }
	Body                   any
	UserInput              any    `json:"userInput"`
	ChatInput              any    `json:"chatInput"`
	UserPrompt             any    `json:"user_prompt"`
	RequestBody            string `json:"request_body"`
	ResponseBody           string `json:"response_body"`
}

// parseChat reads plain text as the message itself; ok is false for JSON it cannot read.
func parseChat(raw string, response bool) (body chatEnvelope, ok bool) {
	raw = strings.TrimSpace(raw)
	if raw == "" || raw[0] != '{' && raw[0] != '[' {
		return chatEnvelope{Text: raw}, true
	}
	if json.Unmarshal([]byte(raw), &body) != nil {
		return chatEnvelope{}, false
	}
	nested := body.RequestBody
	if response {
		nested = body.ResponseBody
	}
	if nested == "" {
		return body, true
	}
	body = chatEnvelope{}
	if json.Unmarshal([]byte(nested), &body) != nil {
		return chatEnvelope{}, false
	}
	return body, true
}

// userText returns the newest user message with text, or the conversation's first one.
func (e chatEnvelope) userText(first bool) string {
	if e.Text != "" {
		return e.Text
	}
	messages := slices.Clone(e.Messages)
	if !first {
		slices.Reverse(messages)
	}
	for _, m := range messages {
		if text := m.text(); m.fromUser() && strings.TrimSpace(text) != "" {
			return text
		}
	}
	for _, field := range []any{e.Prompt, e.UserInput, e.ChatInput, e.UserPrompt} {
		if text, ok := coerceValueToString(field); ok {
			return text
		}
	}
	return e.bodyText(first)
}

// bodyText unwraps a chat body, sent as an object or encoded as a string.
func (e chatEnvelope) bodyText(first bool) string {
	if e.Body == nil {
		return ""
	}
	text, isText := e.Body.(string)
	encoded := []byte(text)
	if !isText {
		encoded, _ = json.Marshal(e.Body)
	}
	var inner chatEnvelope
	if json.Unmarshal(encoded, &inner) != nil {
		return text
	}
	inner.Body = nil
	if isText {
		inner.Text, inner.Prompt = "", "" // more likely JSON the user pasted
	}
	return cmp.Or(inner.userText(first), text)
}
