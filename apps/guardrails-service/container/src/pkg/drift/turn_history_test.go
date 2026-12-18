package drift

import (
	"encoding/json"
	"testing"
)

func TestPreviousCallsKeepLatestTwoDistinctCallsAndPairTheirResponses(t *testing.T) {
	actions := []ActionRecord{
		{Kind: ToolProposed, ToolUseID: "one", Tool: "first", EventTimeMS: 100},
		{Kind: ToolProposed, ToolUseID: "two", Tool: "second", EventTimeMS: 102},
		{Kind: ToolProposed, ToolUseID: "three", Tool: "third", EventTimeMS: 104},
		{Kind: ToolCompleted, ToolUseID: "two", Tool: "second", EventTimeMS: 106, Outcome: OutcomeOK},
		{Kind: ToolCompleted, ToolUseID: "one", Tool: "first", EventTimeMS: 107, Outcome: OutcomeOK},
		{Kind: ToolFailed, ToolUseID: "three", Tool: "third", EventTimeMS: 110, Outcome: OutcomeDenied},
		{Kind: ToolProposed, ToolUseID: "four", Tool: "after_cutoff", EventTimeMS: 111},
	}
	calls, incomplete := previousCalls(actions, 99, 111)
	if incomplete || len(calls) != 2 || calls[0].Proposal.Tool != "second" || calls[0].Response.Outcome != OutcomeOK ||
		calls[1].Proposal.Tool != "third" || calls[1].Response.Outcome != OutcomeDenied {
		t.Fatalf("incorrect prior call window: %+v, incomplete=%t", calls, incomplete)
	}
	calls, incomplete = previousCalls(actions, 99, 110)
	if !incomplete || len(calls) != 2 || calls[1].Response != nil {
		t.Fatalf("response at the next prompt leaked into context: %+v, incomplete=%t", calls, incomplete)
	}
}

func TestDecodePreviousTurnsRetainsMissingPromptAndResponse(t *testing.T) {
	raw, err := json.Marshal(map[string]any{
		"turns": []map[string]any{
			{"anchor": 10, "cutoff": 20, "reply": `{"task":"Describe the Payments backlog","task_truncated":false}`},
			{"anchor": 20, "cutoff": 30, "prompt": `{"task":"Fetch the open ones","task_truncated":true}`},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	history := decodePreviousTurns(string(raw))
	if len(history.turns) != 2 || history.turns[0].Prompt != nil || !history.turns[0].HistoryIncomplete ||
		history.turns[0].AssistantReply.Text != "Describe the Payments backlog" ||
		!history.turns[1].Prompt.Truncated || history.turns[1].AssistantReply != nil ||
		len(history.turns[1].Calls) != 0 {
		t.Fatalf("decoded context lost ordering or gaps: %+v", history)
	}
}
