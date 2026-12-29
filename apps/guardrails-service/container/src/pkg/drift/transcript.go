package drift

import (
	"encoding/json"
	"regexp"
	"strconv"
	"strings"
)

// Claude inference hooks and the Claude Compliance API send parts of a conversation rather than one
// hook event, so one request can carry several events.

const (
	SourceClaudeInference  = "claude_inference"
	SourceClaudeCompliance = "claude_compliance"

	complianceAgent = "Claude Compliance"
	// Tool outputs travel inside these payloads; only their first bytes are kept.
	maxTranscriptBytes = 1024 * 1024
)

// The agent writes these into a user turn; they are not the user's ask.
var (
	harnessBlock    = regexp.MustCompile(`(?is)<system-reminder>.*?</system-reminder>`)
	scaffoldPrompts = []string{"<transcript>", "<local-command"}
)

type transcriptResult struct {
	Name      string `json:"name"`
	ToolUseID string `json:"tool_use_id"`
	IsError   bool   `json:"is_error"`
	Output    string `json:"output"`
}

// inferenceMetadata is what data-ingestion's inference-hook webhook adds to a guardrails call.
type inferenceMetadata struct {
	EventType    string             `json:"event_type"`
	TurnKey      string             `json:"turn_key"`
	ToolName     string             `json:"tool_name"`
	ToolUseID    string             `json:"tool_use_id"`
	ToolInput    json.RawMessage    `json:"tool_input"`
	MCPServer    string             `json:"mcp_server"`
	ToolResults  []transcriptResult `json:"tool_results"`
	PreviousTurn *struct {
		MessageID string `json:"message_id"`
		TurnKey   string `json:"turn_key"`
		Reply     string `json:"reply"`
	} `json:"previous_turn"`
}

// ParseTranscript reads inference-hook and Compliance API traffic. ok is false for any other traffic.
func ParseTranscript(tag, headersJSON, metadata, request, response, timestamp string, responseSide bool) (sessionID string, events []TraceEvent, ok bool, err error) {
	var tags struct {
		Agent     string `json:"ai-agent"`
		Inference string `json:"inference-hooks"`
		EventType string `json:"event_type"`
	}
	if len(tag) > maxHookHeaderBytes || json.Unmarshal([]byte(tag), &tags) != nil {
		return "", nil, false, nil
	}
	event := TraceEvent{}
	switch {
	case tags.Inference != "":
		event.Source = SourceClaudeInference
	case tags.Agent == complianceAgent:
		event.Source = SourceClaudeCompliance
	default:
		return "", nil, false, nil
	}

	var headers map[string]string
	if len(headersJSON) > maxHookHeaderBytes || json.Unmarshal([]byte(headersJSON), &headers) != nil {
		return "", nil, true, errHookHeaders
	}
	if len(metadata) > maxTranscriptBytes || len(request) > maxTranscriptBytes || len(response) > maxTranscriptBytes {
		return "", nil, true, errHookPayload
	}
	sessionID = identifier(headers["x-akto-installer-akto_session_id"])
	event.MessageID = identifier(headers["x-akto-installer-akto_message_id"])
	event.PromptID = event.MessageID
	if ms, parseErr := strconv.ParseInt(timestamp, 10, 64); parseErr == nil && ms > 0 {
		event.EventTimeMS = ms
	}

	if event.Source == SourceClaudeCompliance {
		events, err = complianceEvents(event, request, response, responseSide)
	} else if !responseSide {
		events, err = inferenceEvents(event, tags.EventType, metadata, request)
	}
	return sessionID, events, true, err
}

func inferenceEvents(base TraceEvent, tagEventType, metadata, request string) ([]TraceEvent, error) {
	var meta inferenceMetadata
	if json.Unmarshal([]byte(metadata), &meta) != nil {
		return nil, errHookPayload
	}
	base.PromptID = turnID(base.MessageID, meta.TurnKey)
	switch {
	case meta.EventType == "tool_call":
		if meta.ToolName == "" {
			return nil, nil
		}
		return []TraceEvent{toolEvent(base, ToolProposed, meta.ToolName, meta.MCPServer, meta.ToolUseID, meta.ToolInput)}, nil
	case len(meta.ToolResults) > 0:
		return resultEvents(base, meta.ToolResults), nil
	case tagEventType != "user_prompt":
		return nil, nil
	}

	var payload struct {
		Body string `json:"body"`
	}
	if json.Unmarshal([]byte(request), &payload) != nil {
		return nil, errHookPayload
	}
	var events []TraceEvent
	if previous := meta.PreviousTurn; previous != nil && previous.Reply != "" {
		reply := base
		reply.Kind = TraceStopped
		reply.PromptID = turnID(identifier(previous.MessageID), previous.TurnKey)
		// Stored as said before this prompt, or the judge would not see it as earlier context.
		reply.EventTimeMS--
		reply.Reply, reply.ReplyTruncated = clipUTF8(previous.Reply, maxReplyBytes), len(previous.Reply) > maxReplyBytes
		events = append(events, reply)
	}
	return append(events, promptEvents(base, payload.Body)...), nil
}

// turnID tells apart turns that share a message id: inference hooks count user messages, and that
// count restarts after compaction and in side requests.
func turnID(messageID, turnKey string) string {
	if messageID == "" || turnKey == "" {
		return messageID
	}
	return identifier(messageID + "-" + turnKey)
}

// complianceEvents reads one side of a Compliance API session span.
func complianceEvents(base TraceEvent, request, response string, responseSide bool) ([]TraceEvent, error) {
	payload, role := request, "user"
	if responseSide {
		payload, role = response, "assistant"
	}
	var side struct {
		Role        string             `json:"role"`
		Text        string             `json:"text"`
		ToolResults []transcriptResult `json:"tool_results"`
		ToolCalls   []struct {
			ID    string          `json:"id"`
			Name  string          `json:"name"`
			Input json.RawMessage `json:"input"`
		} `json:"tool_calls"`
	}
	if json.Unmarshal([]byte(payload), &side) != nil {
		return nil, errHookPayload
	}
	switch {
	case side.Role != role: // Chats, activities and single tool-call messages have other shapes.
		return nil, nil
	case !responseSide && len(side.ToolResults) > 0:
		return resultEvents(base, side.ToolResults), nil
	case !responseSide:
		return promptEvents(base, side.Text), nil
	}
	var events []TraceEvent
	for _, call := range side.ToolCalls {
		events = append(events, toolEvent(base, ToolProposed, call.Name, "", call.ID, call.Input))
	}
	if len(events) == 0 && strings.TrimSpace(side.Text) != "" { // A reply with no tool calls ends the turn.
		base.Kind = TraceStopped
		base.Reply, base.ReplyTruncated = clipUTF8(side.Text, maxReplyBytes), len(side.Text) > maxReplyBytes
		events = append(events, base)
	}
	return events, nil
}

func promptEvents(base TraceEvent, text string) []TraceEvent {
	text = strings.TrimSpace(harnessBlock.ReplaceAllString(text, " "))
	if text == "" {
		return nil
	}
	for _, prefix := range scaffoldPrompts {
		if strings.HasPrefix(text, prefix) {
			return nil
		}
	}
	base.Kind = PromptSubmitted
	base.Prompt, base.PromptTruncated = clipUTF8(text, maxAnchorBytes), len(text) > maxAnchorBytes
	return []TraceEvent{base}
}

func resultEvents(base TraceEvent, results []transcriptResult) []TraceEvent {
	events := make([]TraceEvent, 0, len(results))
	for _, result := range results {
		event := toolEvent(base, ToolCompleted, result.Name, "", result.ToolUseID, nil)
		if result.IsError {
			event.Kind, event.Error = ToolFailed, clipUTF8(result.Output, maxSignalBytes)
		} else {
			event.Result = json.RawMessage(`{"isError":false}`)
		}
		events = append(events, event)
	}
	return events
}

func toolEvent(base TraceEvent, kind EventKind, name, server, id string, input json.RawMessage) TraceEvent {
	base.Kind, base.ToolName, base.MCPServer, base.Arguments = kind, name, server, input
	if parts := strings.SplitN(name, "__", 3); len(parts) == 3 && parts[0] == "mcp" {
		base.MCPServer, base.ToolName = parts[1], parts[2]
	}
	base.IsMCP = base.MCPServer != ""
	base.ToolUseID = identifier(id)
	return base
}
