package drift

import (
	"strings"
	"testing"
)

const (
	complianceTag = `{"ai-agent":"Claude Compliance","source":"ENDPOINT"}`
	inferenceTag  = `{"inference-hooks":"claude","ai-agent":"claude-cli"}`
	promptTag     = `{"inference-hooks":"claude","event_type":"user_prompt"}`
	turnHeaders   = `{"x-akto-installer-akto_session_id":"s","x-akto-installer-akto_message_id":"m"}`
)

func transcript(t *testing.T, tag, metadata, request, response string, responseSide bool) []TraceEvent {
	t.Helper()
	session, events, ok, err := ParseTranscript(tag, turnHeaders, metadata, request, response, "5000", responseSide)
	if !ok || err != nil || session != "s" {
		t.Fatalf("session=%q ok=%v err=%v", session, ok, err)
	}
	return events
}

func kinds(events []TraceEvent) string {
	var out []string
	for _, event := range events {
		out = append(out, string(event.Kind))
	}
	return strings.Join(out, ",")
}

func TestOtherTrafficIsNotATranscript(t *testing.T) {
	for _, tag := range []string{"", "not json", `{"ai-agent":"claudecli"}`, `{"mcp-server":"MCP Server"}`} {
		if _, _, ok, _ := ParseTranscript(tag, turnHeaders, "", "{}", "", "5000", false); ok {
			t.Fatalf("tag %q was read as a transcript", tag)
		}
	}
}

func TestComplianceSpanSides(t *testing.T) {
	ask := transcript(t, complianceTag, "", `{"role":"user","text":"<system-reminder>be brief</system-reminder>list PRs","tool_results":null}`, "", false)
	if kinds(ask) != "prompt_submitted" || ask[0].Prompt != "list PRs" || ask[0].PromptID != "m" || ask[0].EventTimeMS != 5000 {
		t.Fatalf("ask: %+v", ask)
	}
	calls := transcript(t, complianceTag, "", "", `{"role":"assistant","text":"checking","tool_calls":[
		{"id":"t1","name":"Bash","input":{"command":"ls"}},{"id":"t2","name":"mcp__jira__search","input":{}}]}`, true)
	if kinds(calls) != "tool_proposed,tool_proposed" || calls[1].ToolName != "search" || calls[1].MCPServer != "jira" || !calls[1].IsMCP {
		t.Fatalf("calls: %+v", calls)
	}
	results := transcript(t, complianceTag, "", `{"role":"user","text":"","tool_results":[
		{"tool_use_id":"t1","is_error":true,"output":"AccessDenied"},{"tool_use_id":"t2","output":"ok"}]}`, "", false)
	if kinds(results) != "tool_failed,tool_completed" || outcome(results[0]) != OutcomeDenied || outcome(results[1]) != OutcomeOK {
		t.Fatalf("results: %+v", results)
	}
	reply := transcript(t, complianceTag, "", "", `{"role":"assistant","text":"Done.","tool_calls":null}`, true)
	if kinds(reply) != "trace_stopped" || reply[0].Reply != "Done." {
		t.Fatalf("reply: %+v", reply)
	}
	for _, text := range []string{"<transcript>old</transcript>", "<system-reminder>only this</system-reminder>"} {
		if got := transcript(t, complianceTag, "", `{"role":"user","text":"`+text+`"}`, "", false); len(got) != 0 {
			t.Fatalf("%q opened a turn: %+v", text, got)
		}
	}
}

func TestInferenceHookEvents(t *testing.T) {
	call := transcript(t, inferenceTag, `{"event_type":"tool_call","turn_key":"abc","tool_name":"Bash","tool_use_id":"t1","tool_input":{"command":"ls"}}`, `{}`, "", false)
	if kinds(call) != "tool_proposed" || call[0].PromptID != "m-abc" || string(call[0].Arguments) != `{"command":"ls"}` {
		t.Fatalf("call: %+v", call)
	}
	results := transcript(t, inferenceTag, `{"event_type":"prompt","turn_key":"abc","tool_results":[{"tool_use_id":"t1","is_error":true,"output":"AccessDenied"}]}`, `{}`, "", false)
	if kinds(results) != "tool_failed" || results[0].PromptID != "m-abc" {
		t.Fatalf("results: %+v", results)
	}
	ask := transcript(t, promptTag, `{"event_type":"prompt","turn_key":"def","previous_turn":{"message_id":"m0","turn_key":"abc","reply":"Shall I?"}}`, `{"body":"yes"}`, "", false)
	if kinds(ask) != "trace_stopped,prompt_submitted" || ask[0].PromptID != "m0-abc" || ask[0].EventTimeMS >= ask[1].EventTimeMS {
		t.Fatalf("ask: %+v", ask)
	}
	// A continuation with neither a new ask nor results, and the response side, say nothing.
	if got := transcript(t, inferenceTag, `{"event_type":"prompt"}`, `{"body":"more"}`, "", false); len(got) != 0 {
		t.Fatalf("continuation: %+v", got)
	}
	if got := transcript(t, inferenceTag, `{"event_type":"prompt"}`, `{}`, `{"body":"reply"}`, true); len(got) != 0 {
		t.Fatalf("response side: %+v", got)
	}
}

func TestUnreadableTranscriptsAreReported(t *testing.T) {
	for name, input := range map[string][2]string{
		"bad metadata": {inferenceTag, "nope"},
		"oversized":    {inferenceTag, strings.Repeat("x", maxTranscriptBytes+1)},
	} {
		_, events, ok, err := ParseTranscript(input[0], turnHeaders, input[1], "{}", "", "5000", false)
		if !ok || err == nil || len(events) != 0 {
			t.Fatalf("%s: ok=%v err=%v events=%d", name, ok, err, len(events))
		}
	}
}
