package drift

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"strconv"
	"strings"
	"unicode/utf8"
)

const (
	maxHookHeaderBytes  = 16 * 1024
	maxHookPayloadBytes = 64 * 1024
	maxAnchorBytes      = 5 * 1024
	maxReplyBytes       = 2 * 1024
)

var (
	errHookHeaders = errors.New("invalid endpoint hook headers")
	errHookPayload = errors.New("invalid endpoint hook payload")
)

var endpointHookSources = map[string]string{
	"x-claude-hook": "claude_code_cli", "x-claudecli-hook": "claude_code_cli",
	"x-codex-hook": "codex_cli", "x-codexcli-hook": "codex_cli",
	"x-cursor-hook": "cursor", "x-gemini-hook": "gemini_cli", "x-geminicli-hook": "gemini_cli",
	"x-vscode-hook": "vscode", "x-copilot-hook": "copilot",
	"x-opencode-hook": "opencode", "x-amp-hook": "amp", "x-pi-hook": "pi",
	"x-kirocli-hook": "kiro_cli", "x-hermes-hook": "hermes",
}

// endpointTagSources recognizes endpoint connector values already present in
// the tag envelope, excluding inference, browser, and Compliance API sources.
var endpointTagSources = map[string]string{
	"claudecli": "claude_code_cli", "claude_code_cli": "claude_code_cli",
	"codexcli": "codex_cli", "codex_cli": "codex_cli",
	"geminicli": "gemini_cli", "gemini_cli": "gemini_cli", "cursor": "cursor",
	"vscode": "vscode", "copilot": "copilot", "github": "copilot", "github_cli": "copilot",
	"opencode": "opencode", "amp": "amp", "pi": "pi", "kirocli": "kiro_cli",
	"kiro_cli": "kiro_cli", "hermes": "hermes",
}

// ParseEndpointHook decodes the wire formats already emitted by endpoint
// hooks. Only one validation direction owns an inline event.
func ParseEndpointHook(tag, headersJSON, request, response, timestamp string, responseSide bool) (sessionID string, event TraceEvent, err error) {
	delivery := requestHook
	if responseSide {
		delivery = responseHook
	}
	return parseEndpointEvent(tag, headersJSON, request, response, timestamp, delivery)
}

type hookDelivery int

const (
	requestHook hookDelivery = iota
	responseHook
)

// IsToolFailure reports whether a hook says a tool call failed.
func IsToolFailure(tag, headersJSON string) bool {
	_, event, _ := parseEndpointEvent(tag, headersJSON, "", "", "", requestHook)
	return event.Kind == ToolFailed
}

func parseEndpointEvent(tag, headersJSON, request, response, timestamp string, delivery hookDelivery) (sessionID string, event TraceEvent, err error) {
	if len(headersJSON) > maxHookHeaderBytes {
		return "", TraceEvent{}, errHookHeaders
	}
	var rawHeaders map[string]string
	if headersJSON != "" && json.Unmarshal([]byte(headersJSON), &rawHeaders) != nil {
		return "", TraceEvent{}, errHookHeaders
	}
	var headers struct{ source, hook, session, prompt, message, tool, server string }
	for name, value := range rawHeaders {
		name = strings.ToLower(name)
		var field *string
		switch name {
		case "x-akto-installer-akto_session_id":
			field = &headers.session
		case "x-akto-installer-prompt_id":
			field = &headers.prompt
		case "x-akto-installer-akto_message_id":
			field = &headers.message
		case "x-akto-installer-tool_use_id":
			field = &headers.tool
		case "x-mcp-server":
			field = &headers.server
		default:
			source, ok := endpointHookSources[name]
			if !ok || value == "" {
				continue
			}
			if headers.source != "" && headers.source != source {
				return "", TraceEvent{}, errHookHeaders
			}
			headers.source = source
			field = &headers.hook
		}
		if *field != "" && value != "" && *field != value {
			return "", TraceEvent{}, errHookHeaders
		}
		if value != "" {
			*field = value
		}
	}

	var tags struct {
		Agent  string `json:"ai-agent"`
		Client string `json:"mcp-client"`
		Hook   string `json:"hook"`
	}
	if tag != "" && len(tag) <= maxHookHeaderBytes && json.Unmarshal([]byte(tag), &tags) == nil {
		src := endpointTagSources[strings.ToLower(tags.Agent)]
		if src == "" {
			src = endpointTagSources[strings.ToLower(tags.Client)]
		}
		if headers.hook != "" && tags.Hook != "" && !strings.EqualFold(headers.hook, tags.Hook) {
			return "", TraceEvent{}, errHookHeaders
		}
		if src != "" {
			// Legacy OpenCode envelopes sometimes use x-claude-hook.
			headers.source = src
			if headers.hook == "" {
				headers.hook = tags.Hook
			}
		}
	}
	switch strings.ToLower(headers.hook) {
	case "userpromptsubmit", "userpromptsubmitted", "beforesubmitprompt", "beforeagent":
		event.Kind = PromptSubmitted
	case "pretooluse", "beforetool", "beforemcpexecution", "beforeshellexecution", "pre_tool_call":
		event.Kind = ToolProposed
	case "posttooluse", "aftertool", "aftermcpexecution", "aftershellexecution", "post_tool_call":
		event.Kind = ToolCompleted
	case "posttoolusefailure":
		event.Kind = ToolFailed
	case "precompact":
		event.Kind = Compacted
		event.CompactionPhase = "before"
	case "postcompact":
		event.Kind = Compacted
		event.CompactionPhase = "after"
	case "stop", "agentstop", "afteragentresponse", "afteragent":
		event.Kind = TraceStopped
	default:
		return "", TraceEvent{}, nil
	}
	if (delivery == responseHook) != (event.Kind == ToolCompleted || event.Kind == TraceStopped) {
		return "", TraceEvent{}, nil
	}

	event.Source = headers.source
	event.PromptID = identifier(headers.prompt)
	event.MessageID = identifier(headers.message)
	if event.PromptID == "" {
		event.PromptID = event.MessageID
	}
	event.ToolUseID = identifier(headers.tool)
	event.MCPServer = headers.server
	if ms, parseErr := strconv.ParseInt(timestamp, 10, 64); parseErr == nil && ms > 0 {
		event.EventTimeMS = ms
	}
	if event.Kind != TraceStopped && event.Kind != Compacted {
		if err := decodeHookRequest(request, &event); err != nil {
			return "", TraceEvent{Kind: event.Kind, Source: event.Source}, err
		}
	}
	if event.Kind == ToolCompleted {
		event.Result = decodeHookResult(response)
	}
	if event.Kind == TraceStopped {
		event.Reply, event.ReplyTruncated = decodeAssistantReply(response)
	}
	if event.ToolUseID == "" && (event.Kind == ToolProposed || event.Kind == ToolCompleted || event.Kind == ToolFailed) {
		event.ToolUseID = callID(event.ToolName, event.Arguments)
	}
	return identifier(headers.session), event, nil
}

// callID names a call for hooks that send no tool-use id. A call and its result carry the same tool
// and arguments, so they get the same id. So does an identical repeat within the turn.
func callID(tool string, args json.RawMessage) string {
	// An MCP proposal names the bare tool; a failure hook names it mcp__server__tool.
	if parts := strings.SplitN(tool, "__", 3); len(parts) == 3 && parts[0] == "mcp" {
		tool = parts[2]
	}
	canonical := []byte(args)
	var value any
	if json.Unmarshal(args, &value) == nil {
		if encoded, err := json.Marshal(value); err == nil {
			canonical = encoded
		}
	}
	sum := sha256.Sum256(append([]byte(tool+"\x00"), canonical...))
	return "call-" + hex.EncodeToString(sum[:16])
}

func decodeAssistantReply(response string) (string, bool) {
	if len(response) > maxHookPayloadBytes {
		return "", false
	}
	var payload struct {
		Body string `json:"body"`
	}
	if json.Unmarshal([]byte(response), &payload) != nil || strings.TrimSpace(payload.Body) == "" {
		return "", false
	}
	return clipUTF8(payload.Body, maxReplyBytes), len(payload.Body) > maxReplyBytes
}

type hookRequest struct {
	Body     json.RawMessage `json:"body"`
	ToolName string          `json:"toolName"`
	Tool     string          `json:"tool"`
	Args     json.RawMessage `json:"args"`
	Method   string          `json:"method"`
	Name     string          `json:"tool_name"`
	Input    json.RawMessage `json:"tool_input"`
	ToolArgs json.RawMessage `json:"toolArgs"`
	Error    string          `json:"error"`
	Params   struct {
		Name      string          `json:"name"`
		Arguments json.RawMessage `json:"arguments"`
	} `json:"params"`
}

func decodeHookRequest(request string, event *TraceEvent) error {
	if len(request) > maxHookPayloadBytes {
		return errHookPayload
	}
	var payload hookRequest
	if json.Unmarshal([]byte(request), &payload) != nil {
		return errHookPayload
	}
	switch {
	case event.Kind == PromptSubmitted:
		if json.Unmarshal(payload.Body, &event.Prompt) != nil {
			var body struct {
				Prompt string `json:"prompt"`
			}
			if json.Unmarshal(payload.Body, &body) != nil {
				return errHookPayload
			}
			event.Prompt = body.Prompt
		}
		if strings.TrimSpace(event.Prompt) == "" {
			return errHookPayload
		}
		if len(event.Prompt) > maxAnchorBytes {
			event.Prompt = clipUTF8(event.Prompt, maxAnchorBytes)
			event.PromptTruncated = true
		}
	default:
		event.ToolName, event.Arguments, event.IsMCP = payload.tool()
		if event.ToolName == "" && payload.Method != "tools/call" {
			var body hookRequest
			if json.Unmarshal(unwrapJSONString(payload.Body), &body) != nil {
				return errHookPayload
			}
			event.ToolName, event.Arguments, event.IsMCP = body.tool()
			event.Error = body.Error
		}
		if event.Error == "" {
			event.Error = payload.Error
		}
		if event.ToolName == "" {
			return errHookPayload
		}
	}
	return nil
}

func (p hookRequest) tool() (name string, args json.RawMessage, mcp bool) {
	switch {
	case p.Method == "tools/call":
		return p.Params.Name, p.Params.Arguments, true
	case p.ToolName != "":
		args := p.ToolArgs
		if len(args) == 0 {
			args = p.Body
		}
		return p.ToolName, args, false
	case p.Name != "":
		return p.Name, p.Input, false
	default:
		return p.Tool, p.Args, false
	}
}

func unwrapJSONString(body json.RawMessage) json.RawMessage {
	if len(body) > 0 && body[0] == '"' {
		var text string
		if json.Unmarshal(body, &text) == nil {
			return json.RawMessage(text)
		}
	}
	return body
}

func decodeHookResult(response string) json.RawMessage {
	if len(response) > maxSignalBytes {
		return nil
	}
	var payload struct {
		Result json.RawMessage `json:"result"`
		Body   json.RawMessage `json:"body"`
	}
	if json.Unmarshal([]byte(response), &payload) != nil {
		return nil
	}
	if payload.Result != nil {
		return payload.Result
	}
	var body struct {
		Result json.RawMessage `json:"result"`
	}
	if json.Unmarshal(unwrapJSONString(payload.Body), &body) != nil {
		return nil
	}
	return body.Result
}

func clipUTF8(value string, limit int) string {
	if len(value) <= limit {
		return value
	}
	for !utf8.RuneStart(value[limit]) {
		limit--
	}
	return value[:limit]
}
