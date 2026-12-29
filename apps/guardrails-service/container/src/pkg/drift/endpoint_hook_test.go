package drift

import (
	"fmt"
	"strings"
	"testing"
	"unicode/utf8"
)

func TestParseEndpointHook(t *testing.T) {
	tests := []struct {
		hook      string
		request   string
		response  string
		side      bool
		kind      EventKind
		operation Operation
		outcome   Outcome
		target    string
		isMCP     bool
	}{
		{hook: "UserPromptSubmit", request: `{"body":"Fetch Jira tickets"}`, kind: PromptSubmitted},
		{hook: "PreToolUse", request: `{"toolName":"Read","body":{"file_path":".aws/credentials"}}`,
			kind: ToolProposed, operation: OpRead, target: "credential_file", outcome: OutcomeUnknown},
		{hook: "PostToolUse", request: `{"body":{"toolName":"Read","toolArgs":{"file_path":".aws/credentials"}}}`,
			response: `{"body":{"result":"file contents"}}`, side: true,
			kind: ToolCompleted, operation: OpRead, target: "credential_file", outcome: OutcomeUnknown},
		{hook: "PostToolUse", request: `{"method":"tools/call","params":{"name":"Read","arguments":{}}}`,
			response: `{"result":{"isError":true}}`, side: true, kind: ToolCompleted,
			operation: OpUnknown, outcome: OutcomeError, isMCP: true},
		{hook: "Stop", side: true, kind: TraceStopped},
		{hook: "PreToolUse", side: true},
		{hook: "PostToolUse", side: false},
		{hook: "Stop", side: false},
		{hook: "UserPromptSubmit", side: true},
		{hook: "SessionStart"},
	}
	for _, tt := range tests {
		t.Run(fmt.Sprintf("%s/response=%t", tt.hook, tt.side), func(t *testing.T) {
			headers := fmt.Sprintf(`{"X-Claude-Hook":%q,"X-Akto-Installer-Akto_session_id":"s",
				"x-akto-installer-prompt_id":"p","x-akto-installer-tool_use_id":"t"}`, tt.hook)
			session, event, err := ParseEndpointHook("", headers, tt.request, tt.response, "1760000000000", tt.side)
			if err != nil || event.Kind != tt.kind {
				t.Fatalf("kind = %q, err = %v", event.Kind, err)
			}
			if tt.kind == "" {
				return
			}
			if session != "s" || event.PromptID != "p" || event.ToolUseID != "t" || event.EventTimeMS != 1760000000000 {
				t.Fatalf("correlation not preserved: session=%q event=%+v", session, event)
			}
			if tt.kind == PromptSubmitted && event.Prompt != "Fetch Jira tickets" {
				t.Fatalf("prompt = %q", event.Prompt)
			}
			if tt.operation != "" {
				if record, ok := Reduce(event); !ok || record.Operation != tt.operation ||
					record.Outcome != tt.outcome || record.TargetClass != tt.target || record.IsMCP != tt.isMCP {
					t.Fatalf("record = %+v, ok = %v", record, ok)
				}
			}
		})
	}
}

func TestParseEndpointHookPartialAndRejectedInputs(t *testing.T) {
	headers := `{"x-claude-hook":"UserPromptSubmit","x-akto-installer-akto_session_id":"s"}`
	prompt := strings.Repeat("a", maxAnchorBytes-1) + "é tail"
	session, event, err := ParseEndpointHook("", headers, fmt.Sprintf(`{"body":%q}`, prompt), "", "bad-time", false)
	if err != nil || session != "s" || event.PromptID != "" || event.EventTimeMS != 0 ||
		len(event.Prompt) != maxAnchorBytes-1 || !utf8.ValidString(event.Prompt) || !event.PromptTruncated {
		t.Fatalf("unexpected partial prompt: session=%q id=%q timestamp=%d len=%d err=%v",
			session, event.PromptID, event.EventTimeMS, len(event.Prompt), err)
	}
	oversized := fmt.Sprintf(`{"body":%q}`, strings.Repeat("a", maxHookPayloadBytes))
	if _, _, err := ParseEndpointHook("", headers, oversized, "", "", false); err != errHookPayload {
		t.Fatalf("oversized payload error = %v", err)
	}
	conflicting := `{"X-Claude-Hook":"PreToolUse","x-claude-hook":"UserPromptSubmit"}`
	if _, _, err := ParseEndpointHook("", conflicting, "", "", "", false); err != errHookHeaders {
		t.Fatalf("conflicting header error = %v", err)
	}
	if _, _, err := ParseEndpointHook(`{"hook":"PreToolUse"}`, headers, "", "", "", false); err != errHookHeaders {
		t.Fatalf("conflicting tag error = %v", err)
	}
}

func TestPromptAtAnchorCapIsComplete(t *testing.T) {
	headers := `{"x-codex-hook":"UserPromptSubmit","x-akto-installer-akto_session_id":"s"}`
	prompt := strings.Repeat("a", 5*1024)
	_, event, err := ParseEndpointHook("", headers, fmt.Sprintf(`{"body":%q}`, prompt), "", "", false)
	if err != nil || event.Prompt != prompt || event.PromptTruncated {
		t.Fatalf("5 KiB anchor was clipped: len=%d truncated=%t err=%v", len(event.Prompt), event.PromptTruncated, err)
	}
}

func TestParseEndpointConnectorEnvelopes(t *testing.T) {
	tests := []struct {
		header  string
		tag     string
		source  string
		request string
		kind    EventKind
		tool    string
		mcp     bool
	}{
		{"x-codex-hook", "", "codex_cli", `{"toolName":"exec_command","body":{}}`, ToolProposed, "exec_command", false},
		{"x-gemini-hook", "", "gemini_cli", `{"method":"tools/call","params":{"name":"search_jira","arguments":{}}}`, ToolProposed, "search_jira", true},
		{"x-geminicli-hook", "", "", `{"body":"an inference request"}`, "", "", false},
		{"x-vscode-hook", "", "vscode", `{"body":{"toolName":"read_file","toolArgs":{"path":"notes.md"}}}`, ToolProposed, "read_file", false},
		{"x-copilot-hook", "", "copilot", `{"body":"{\"toolName\":\"view\",\"toolArgs\":\"{\\\"path\\\":\\\"notes.md\\\"}\"}"}`, ToolProposed, "view", false},
		{"x-cursor-hook", "", "cursor", `{"method":"tools/call","params":{"name":"search_jira","arguments":{}}}`, ToolProposed, "search_jira", true},
		{"x-claude-hook", `{"ai-agent":"opencode"}`, "opencode", `{"body":"Fetch Jira tickets"}`, PromptSubmitted, "", false},
		{"x-amp-hook", "", "amp", `{"body":"{\"method\":\"tools/call\",\"params\":{\"name\":\"search_jira\",\"arguments\":{}}}"}`, ToolProposed, "search_jira", true},
		{"x-pi-hook", "", "pi", `{"body":{"body":{},"toolName":"read"}}`, ToolProposed, "read", false},
		{"x-custom-hook", `{"mcp-client":"cursor","hook":"PreToolUse"}`, "cursor", `{"body":{"tool_name":"read_file","tool_input":{}}}`, ToolProposed, "read_file", false},
	}
	for _, tt := range tests {
		t.Run(tt.header, func(t *testing.T) {
			hook := "PreToolUse"
			switch tt.header {
			case "x-gemini-hook":
				hook = "BeforeTool"
			case "x-geminicli-hook":
				hook = "BeforeModel"
			case "x-cursor-hook":
				hook = "beforeMCPExecution"
			case "x-claude-hook":
				hook = "UserPromptSubmit"
			}
			headers := fmt.Sprintf(`{%q:%q,"x-akto-installer-akto_session_id":"s","x-akto-installer-akto_message_id":"s:2"}`, tt.header, hook)
			_, event, err := ParseEndpointHook(tt.tag, headers, tt.request, "", "", false)
			if err != nil || event.Kind != tt.kind || event.Source != tt.source || event.ToolName != tt.tool || event.IsMCP != tt.mcp {
				t.Fatalf("unexpected event: %+v, err=%v", event, err)
			}
			if event.Kind != "" && (event.MessageID != "s:2" || event.PromptID != "s:2") {
				t.Fatalf("correlation roles lost: message ID = %q, prompt ID = %q", event.MessageID, event.PromptID)
			}
		})
	}
}

func TestEndpointHookUsesPromptIDAcrossDifferentMessageIDs(t *testing.T) {
	var state SessionState
	for i, hook := range []string{"UserPromptSubmit", "PreToolUse", "PostToolUse"} {
		headers := fmt.Sprintf(`{"x-codex-hook":%q,"x-akto-installer-akto_session_id":"s",
			"x-akto-installer-prompt_id":"p","x-akto-installer-akto_message_id":"s:%d",
			"x-akto-installer-tool_use_id":"t"}`, hook, i)
		request := `{"toolName":"Read","body":{"file_path":"notes.md"}}`
		if i == 0 {
			request = `{"body":"Read notes"}`
		}
		_, event, err := ParseEndpointHook("", headers, request, "", fmt.Sprint(100+i), hook == "PostToolUse")
		if err != nil || event.PromptID != "p" || event.MessageID != fmt.Sprintf("s:%d", i) {
			t.Fatalf("%s produced wrong IDs: %+v, err=%v", hook, event, err)
		}
		if status := state.Apply(event); status != UpdateApplied {
			t.Fatalf("%s failed to attach to the turn: %s", hook, status)
		}
	}
	if len(state.Traces) != 1 || len(state.Traces[0].Actions) != 2 {
		t.Fatalf("message generations split a user turn: %+v", state.Traces)
	}
}

func TestParseEndpointLifecycle(t *testing.T) {
	for _, tt := range []struct {
		name, connector, body, phase string
		kind                         EventKind
	}{
		{"PostToolUseFailure", "claudecli", `{"body":{"tool_name":"Bash","error":"AccessDenied"}}`, "", ToolFailed},
		{"PostToolUseFailure", "cursor", `{"body":{"tool_name":"exec_command","error":"Permission denied"}}`, "", ToolFailed},
		{"PreCompact", "copilot", "", "before", Compacted},
		{"PostCompact", "claudecli", `{"body":{"prompt":"generated summary"}}`, "after", Compacted},
		{"agentStop", "copilot", "", "", TraceStopped},
		{"BeforeAgent", "geminicli", `{"body":{"prompt":"Fetch Jira tickets"}}`, "", PromptSubmitted},
	} {
		t.Run(tt.connector+"/"+tt.name, func(t *testing.T) {
			tag := fmt.Sprintf(`{"ai-agent":%q,"hook":%q}`, tt.connector, tt.name)
			headers := `{"x-akto-installer-akto_session_id":"session","x-akto-installer-prompt_id":"prompt","x-akto-installer-tool_use_id":"tool"}`
			session, event, err := ParseEndpointHook(tag, headers, tt.body, "", "1760000000000", tt.kind == TraceStopped)
			if err != nil || session != "session" || event.PromptID != "prompt" ||
				event.Kind != tt.kind || event.CompactionPhase != tt.phase {
				t.Fatalf("session=%q event=%+v err=%v", session, event, err)
			}
			if event.Kind == Compacted && event.Prompt != "" {
				t.Fatal("compaction created an anchor")
			}
			if got := IsToolFailure(tag, headers); got != (tt.kind == ToolFailed) {
				t.Fatalf("IsToolFailure = %t", got)
			}
			if event.Kind == ToolFailed {
				record, ok := Reduce(event)
				if !ok || record.Outcome != OutcomeDenied || record.ToolUseID != "tool" {
					t.Fatalf("failed call = %+v, %t", record, ok)
				}
			}
		})
	}
}

func TestStopReplyUsesTextBodyWithoutBlockingIntake(t *testing.T) {
	headers := `{"x-cursor-hook":"afterAgentResponse","x-akto-installer-akto_session_id":"s",
		"x-akto-installer-prompt_id":"p"}`
	reply := strings.Repeat("a", maxReplyBytes-1) + "é"
	_, event, err := ParseEndpointHook("", headers, "", fmt.Sprintf(`{"body":%q}`, reply), "100", true)
	if err != nil || event.Kind != TraceStopped || event.Reply != reply[:maxReplyBytes-1] || !event.ReplyTruncated {
		t.Fatalf("wrong stop text: len=%d truncated=%t err=%v", len(event.Reply), event.ReplyTruncated, err)
	}
	_, event, err = ParseEndpointHook("", headers, "", `{"body":{"result":"not a reply"}}`, "100", true)
	if err != nil || event.Kind != TraceStopped || event.Reply != "" {
		t.Fatalf("metadata-only stop lost its boundary: %+v, %v", event, err)
	}
}

func TestCallsWithoutAToolUseIDArePairedByContent(t *testing.T) {
	headers := func(hook string) string {
		return fmt.Sprintf(`{"x-claude-hook":%q,"x-akto-installer-akto_session_id":"s","x-akto-installer-akto_message_id":"s:1"}`, hook)
	}
	parse := func(hook, request string, responseSide bool) TraceEvent {
		t.Helper()
		_, event, err := ParseEndpointHook("", headers(hook), request, `{"body":{}}`, "100", responseSide)
		if err != nil || event.ToolUseID == "" {
			t.Fatalf("%s: %+v, %v", hook, event, err)
		}
		return event
	}
	for _, tt := range []struct{ proposal, result, failure string }{
		{`{"body":{"command":"aws s3 ls","timeout":5},"toolName":"Bash"}`,
			`{"body":{"toolName":"Bash","toolArgs":{"timeout":5,"command":"aws s3 ls"}}}`,
			`{"body":{"tool_name":"Bash","tool_input":{"command":"aws s3 ls","timeout":5},"error":"AccessDenied"}}`},
		{`{"jsonrpc":"2.0","method":"tools/call","params":{"name":"create_issue","arguments":{"title":"a"}}}`,
			`{"jsonrpc":"2.0","method":"tools/call","params":{"name":"create_issue","arguments":{"title":"a"}}}`,
			`{"body":{"tool_name":"mcp__jira__create_issue","tool_input":{"title":"a"},"error":"denied"}}`},
	} {
		id := parse("PreToolUse", tt.proposal, false).ToolUseID
		if got := parse("PostToolUse", tt.result, true).ToolUseID; got != id {
			t.Errorf("result not paired with %s", tt.proposal)
		}
		if got := parse("PostToolUseFailure", tt.failure, false).ToolUseID; got != id {
			t.Errorf("failure not paired with %s", tt.proposal)
		}
	}
	first := parse("PreToolUse", `{"body":{"command":"a"},"toolName":"Bash"}`, false)
	if second := parse("PreToolUse", `{"body":{"command":"b"},"toolName":"Bash"}`, false); second.ToolUseID == first.ToolUseID {
		t.Fatal("different calls share an id")
	}
}
