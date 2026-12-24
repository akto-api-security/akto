package validator

import (
	"cmp"
	"encoding/json"
	"slices"
	"strings"
)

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
	Text, Prompt string
	Messages     []chatMessage
	Body         any
	UserInput    any    `json:"userInput"`
	ChatInput    any    `json:"chatInput"`
	UserPrompt   any    `json:"user_prompt"`
	RequestBody  string `json:"request_body"`
}

// firstPromptText reads the user's own words, or plain text as it is; empty when there are none.
func firstPromptText(payload string, first bool) string {
	payload = strings.TrimSpace(payload)
	if payload == "" || payload[0] != '{' && payload[0] != '[' {
		return payload
	}
	var body chatEnvelope
	if json.Unmarshal([]byte(payload), &body) != nil {
		return ""
	}
	if nested := body.RequestBody; nested != "" {
		body = chatEnvelope{}
		if json.Unmarshal([]byte(nested), &body) != nil {
			return ""
		}
	}
	return strings.TrimSpace(body.userText(first))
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
