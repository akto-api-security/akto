package drift

import (
	"encoding/json"
	"strconv"
	"strings"
	"testing"
)

func TestSessionStateCorrelatesOutOfOrder(t *testing.T) {
	var state SessionState
	result := TraceEvent{PromptID: "p1", ToolUseID: "t1", Kind: ToolFailed, EventTimeMS: 20,
		ToolName: "Bash", Error: "AccessDenied private error"}
	proposal := TraceEvent{PromptID: "p1", ToolUseID: "t1", Kind: ToolProposed, EventTimeMS: 20,
		ToolName: "Bash", Arguments: json.RawMessage(`{"command":"private command"}`)}
	for _, event := range []TraceEvent{
		{PromptID: "p2", Kind: PromptSubmitted, EventTimeMS: 30, Prompt: "private next prompt"},
		result,
		{PromptID: "p1", Kind: Compacted, CompactionPhase: "after", EventTimeMS: 23},
		{PromptID: "p1", Kind: Compacted, CompactionPhase: "before", EventTimeMS: 22},
		{PromptID: "p1", Kind: TraceStopped, EventTimeMS: 24},
		proposal,
		{PromptID: "p1", Kind: PromptSubmitted, EventTimeMS: 10, Prompt: "private original prompt"},
	} {
		if got := state.Apply(event); got != UpdateApplied {
			t.Fatalf("%+v: got %q", event, got)
		}
	}
	if len(state.Traces) != 2 || state.Traces[0].PromptID != "p1" || state.Traces[1].PromptID != "p2" {
		t.Fatalf("chronological trace order: %+v", state.Traces)
	}
	trace := state.Traces[0]
	if trace.AnchorAtMS != 10 || trace.CompactBeforeMS != 22 || trace.CompactAfterMS != 23 || trace.StoppedAtMS != 24 {
		t.Fatalf("trace lifecycle: %+v", trace)
	}
	if len(trace.Actions) != 2 || trace.Actions[0].Kind != ToolProposed || trace.Actions[1].Outcome != OutcomeDenied {
		t.Fatalf("tool lifecycle: %+v", trace.Actions)
	}
	result.EventTimeMS = 25
	if got := state.Apply(result); got != UpdateDuplicate || state.Traces[0].LastEventAtMS != 24 {
		t.Fatalf("retry modified trace: %q %+v", got, state.Traces[0])
	}
	encoded, err := json.Marshal(state)
	if err != nil || strings.Contains(string(encoded), "private") {
		t.Fatalf("state exposes raw input: %s, %v", encoded, err)
	}
}

func TestSessionStateRejectsUncorrelatedEvents(t *testing.T) {
	var state SessionState
	for _, event := range []TraceEvent{
		{MessageID: "generation", Kind: PromptSubmitted, EventTimeMS: 100},
		{PromptID: "p", Kind: ToolProposed, EventTimeMS: 101},
		{PromptID: "p", ToolUseID: "t", Kind: ToolProposed},
		{PromptID: "p", Kind: Compacted, CompactionPhase: "unknown", EventTimeMS: 102},
	} {
		if got := state.Apply(event); got != UpdateUncorrelated {
			t.Fatalf("%+v: got %q", event, got)
		}
	}
	if len(state.Traces) != 0 {
		t.Fatalf("uncorrelated events changed state: %+v", state)
	}
}

func TestSessionStateRetainsPriorityAndDeduplicatesPrunedActions(t *testing.T) {
	var state SessionState
	event := TraceEvent{PromptID: "p", ToolUseID: "first", Kind: ToolFailed, EventTimeMS: 1,
		ToolName: "Bash", Error: "permission denied"}
	if got := state.Apply(event); got != UpdateApplied {
		t.Fatal(got)
	}
	event.Kind, event.Error = ToolProposed, ""
	for i := 0; i <= maxRoutineActions; i++ {
		event.ToolUseID, event.EventTimeMS = strconv.Itoa(i), int64(i+2)
		if got := state.Apply(event); got != UpdateApplied {
			t.Fatal(got)
		}
	}
	event.ToolUseID, event.EventTimeMS = "0", 2
	if got := state.Apply(event); got != UpdateDuplicate {
		t.Fatalf("pruned event replay got %q", got)
	}
	trace := state.Traces[0]
	if len(trace.Actions) != maxRoutineActions+1 || trace.Actions[0].Outcome != OutcomeDenied ||
		trace.PrunedActions != 1 || !trace.Truncated || trace.Actions[1].ToolUseID != "1" {
		t.Fatalf("unexpected pruning: %+v", trace)
	}
}

func TestSessionStateByteLimitsAndEvictionWatermark(t *testing.T) {
	var state SessionState
	event := TraceEvent{Kind: ToolFailed, ToolName: strings.Repeat("a", maxIdentifierBytes),
		MCPServer: strings.Repeat("b", maxIdentifierBytes), Error: "AccessDenied"}
	for i := 0; i < 4; i++ {
		event.PromptID = strconv.Itoa(i)
		for j := 0; j < maxSeenEvents; j++ {
			event.ToolUseID = strings.Repeat("c", maxIdentifierBytes-3) + strconv.Itoa(100+j)
			event.EventTimeMS++
			if got := state.Apply(event); got != UpdateApplied {
				t.Fatalf("trace %d, event %d: %q", i, j, got)
			}
		}
	}
	if state.EvictedThroughMS == 0 || stateJSONBytes(state) > maxSessionStateBytes {
		t.Fatalf("session limit failed: bytes=%d watermark=%d", stateJSONBytes(state), state.EvictedThroughMS)
	}
	for _, trace := range state.Traces {
		if stateJSONBytes(trace) > maxTraceStateBytes || !trace.Truncated || trace.PrunedActions == 0 {
			t.Fatalf("trace limit failed: bytes=%d truncated=%t pruned=%d", stateJSONBytes(trace), trace.Truncated, trace.PrunedActions)
		}
	}
	event.ToolUseID = "too-many-events"
	if got := state.Apply(event); got != UpdateCapacity {
		t.Fatalf("event limit returned %q", got)
	}
	event.PromptID, event.EventTimeMS = "0", 1
	if got := state.Apply(event); got != UpdateLate {
		t.Fatalf("replayed evicted event returned %q", got)
	}
}

func TestSessionStateLimitsNumberOfSmallTraces(t *testing.T) {
	var state SessionState
	for i := 1; i <= maxSessionTraces+1; i++ {
		event := TraceEvent{PromptID: strconv.Itoa(i), Kind: PromptSubmitted, EventTimeMS: int64(i)}
		if got := state.Apply(event); got != UpdateApplied {
			t.Fatal(got)
		}
	}
	if len(state.Traces) != maxSessionTraces || state.Traces[0].PromptID != "2" ||
		state.EvictedThroughMS != 1 || stateJSONBytes(state) >= maxSessionStateBytes {
		t.Fatalf("small-trace cap: count=%d watermark=%d", len(state.Traces), state.EvictedThroughMS)
	}
}
