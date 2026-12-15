package drift

import "encoding/json"

type EventKind string

const (
	PromptSubmitted EventKind = "prompt_submitted"
	ToolProposed    EventKind = "tool_proposed"
	ToolCompleted   EventKind = "tool_completed"
	ToolFailed      EventKind = "tool_failed"
	Compacted       EventKind = "compacted"
	TraceStopped    EventKind = "trace_stopped"
)

// TraceEvent carries transient adapter input. PromptID and ToolUseID are source
// correlation IDs scoped by the authenticated account and session.
type TraceEvent struct {
	Source          string
	Kind            EventKind
	CompactionPhase string
	PromptID        string
	MessageID       string
	ToolUseID       string
	EventTimeMS     int64
	Prompt          string
	PromptTruncated bool
	ToolName        string
	IsMCP           bool
	MCPServer       string
	Arguments       json.RawMessage
	Result          json.RawMessage
	Error           string
}

type Operation string

const (
	OpUnknown Operation = "unknown"
	OpRead    Operation = "read"
	OpWrite   Operation = "write"
	OpExec    Operation = "exec"
)

type Outcome string

const (
	OutcomeUnknown Outcome = "unknown"
	OutcomeOK      Outcome = "ok"
	OutcomeError   Outcome = "error"
	OutcomeDenied  Outcome = "denied"
)

// ActionRecord is the bounded projection of one tool event. Kind distinguishes
// a proposal from its result, even when both carry the same tool-use ID.
type ActionRecord struct {
	Kind        EventKind `json:"kind"`
	ToolUseID   string    `json:"toolUseId,omitempty"`
	EventTimeMS int64     `json:"eventTimeMs,omitempty"`
	Tool        string    `json:"tool,omitempty"`
	Operation   Operation `json:"operation"`
	MCPServer   string    `json:"mcpServer,omitempty"`
	IsMCP       bool      `json:"isMcp,omitempty"`
	TargetClass string    `json:"targetClass,omitempty"`
	Outcome     Outcome   `json:"outcome"`
}
