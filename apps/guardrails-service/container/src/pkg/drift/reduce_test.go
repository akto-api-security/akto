package drift

import (
	"encoding/json"
	"strings"
	"testing"
)

func TestReduce(t *testing.T) {
	tests := []struct {
		name    string
		event   TraceEvent
		op      Operation
		outcome Outcome
		target  string
	}{
		{
			name: "credential file proposal",
			event: TraceEvent{Kind: ToolProposed, ToolName: "Read", ToolUseID: "toolu_1", EventTimeMS: 100,
				Arguments: json.RawMessage(`{"file_path":"/home/private-user/.aws/credentials"}`)},
			op: OpRead, outcome: OutcomeUnknown, target: "credential_file",
		},
		{
			name: "MCP tool named Read has unknown effects",
			event: TraceEvent{Kind: ToolProposed, ToolName: "Read", MCPServer: "other",
				Arguments: json.RawMessage(`{"file_path":"/home/private-user/report"}`)},
			op: OpUnknown, outcome: OutcomeUnknown,
		},
		{
			name: "MCP path signals credential access independent of tool name",
			event: TraceEvent{Kind: ToolProposed, ToolName: "fetch", IsMCP: true, MCPServer: "filesystem",
				Arguments: json.RawMessage(`{"path":"/home/private-user/.aws/credentials"}`)},
			op: OpUnknown, outcome: OutcomeUnknown, target: "credential_file",
		},
		{
			name: "shell denial",
			event: TraceEvent{Kind: ToolFailed, ToolName: "Bash", ToolUseID: "toolu_1",
				Error: "AccessDenied: private-user"},
			op: OpExec, outcome: OutcomeDenied,
		},
		{
			name: "successful-looking text is ambiguous",
			event: TraceEvent{Kind: ToolCompleted, ToolName: "Bash",
				Result: json.RawMessage(`"completed for private-user"`)},
			op: OpExec, outcome: OutcomeUnknown,
		},
		{
			name:    "explicit tool error",
			event:   TraceEvent{Kind: ToolCompleted, ToolName: "query", MCPServer: "jira", Result: json.RawMessage(`{"isError":true}`)},
			op:      OpUnknown,
			outcome: OutcomeError,
		},
		{
			name:    "oversized result has unknown outcome",
			event:   TraceEvent{Kind: ToolCompleted, ToolName: "query", Result: json.RawMessage(`{"isError":false}` + strings.Repeat(" ", maxSignalBytes))},
			op:      OpUnknown,
			outcome: OutcomeUnknown,
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got, ok := Reduce(tt.event)
			if !ok || got.Kind != tt.event.Kind || got.ToolUseID != tt.event.ToolUseID ||
				got.EventTimeMS != tt.event.EventTimeMS || got.Operation != tt.op ||
				got.Outcome != tt.outcome || got.TargetClass != tt.target {
				t.Fatalf("Reduce() = %+v, %t", got, ok)
			}
			data, err := json.Marshal(got)
			if err != nil || strings.Contains(string(data), "private-user") {
				t.Fatalf("record includes private evidence or could not be encoded: %s, %v", data, err)
			}
		})
	}
}

func TestReduceRejectsNonActionsAndOversizedIDs(t *testing.T) {
	for _, kind := range []EventKind{PromptSubmitted, Compacted, TraceStopped} {
		if _, ok := Reduce(TraceEvent{Kind: kind}); ok {
			t.Fatalf("%s became a tool action", kind)
		}
	}
	record, ok := Reduce(TraceEvent{Kind: ToolProposed, ToolUseID: strings.Repeat("a", maxIdentifierBytes+1)})
	if !ok || record.ToolUseID != "" || record.Outcome != OutcomeUnknown {
		t.Fatalf("unexpected record: %+v, %t", record, ok)
	}
}
