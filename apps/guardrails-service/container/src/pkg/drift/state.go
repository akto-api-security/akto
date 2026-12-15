package drift

import (
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"slices"
	"strconv"
	"strings"
)

const (
	maxTraceStateBytes   = 12 * 1024
	maxSessionStateBytes = 30 * 1024
	maxSessionTraces     = 50
	maxRoutineActions    = 25
	maxSeenEvents        = 256
)

type UpdateStatus string

const (
	UpdateApplied      UpdateStatus = "applied"
	UpdateDuplicate    UpdateStatus = "duplicate"
	UpdateUncorrelated UpdateStatus = "uncorrelated"
	UpdateLate         UpdateStatus = "late"
	UpdateCapacity     UpdateStatus = "capacity"
	UpdateInvalidTime  UpdateStatus = "invalid_event_time"
)

// SessionState is the projection for one authenticated account, connector,
// and session. A writer must apply changes atomically against its stored version.
type SessionState struct {
	Traces           []TraceState `json:"traces"`
	EvictedThroughMS int64        `json:"evictedThroughMs,omitempty"`
}

type TraceState struct {
	PromptID        string         `json:"promptId"`
	AnchorAtMS      int64          `json:"anchorAtMs,omitempty"`
	LastEventAtMS   int64          `json:"lastEventAtMs"`
	StoppedAtMS     int64          `json:"stoppedAtMs,omitempty"`
	CompactBeforeMS int64          `json:"compactBeforeMs,omitempty"`
	CompactAfterMS  int64          `json:"compactAfterMs,omitempty"`
	Actions         []ActionRecord `json:"actions,omitempty"`
	Seen            []string       `json:"seen"`
	PrunedActions   int            `json:"prunedActions,omitempty"`
	Truncated       bool           `json:"truncated"`
}

// Apply folds a correlated event into a bounded session snapshot. Delivery
// order does not define the active user turn: a tool event can arrive before
// its prompt and an older turn can still receive its late events.
func (s *SessionState) Apply(event TraceEvent) UpdateStatus {
	promptID := identifier(event.PromptID)
	if promptID == "" || event.EventTimeMS <= 0 {
		return UpdateUncorrelated
	}
	fingerprint, ok := stateEventID(event)
	if !ok {
		return UpdateUncorrelated
	}

	index := slices.IndexFunc(s.Traces, func(trace TraceState) bool {
		return trace.PromptID == promptID
	})
	if index == -1 {
		if event.EventTimeMS <= s.EvictedThroughMS {
			return UpdateLate
		}
		index = len(s.Traces)
		s.Traces = append(s.Traces, TraceState{PromptID: promptID})
	}
	trace := &s.Traces[index]
	if slices.Contains(trace.Seen, fingerprint) {
		return UpdateDuplicate
	}
	// Keep the seen set intact when pruning actions, so even retries of
	// pruned records are idempotent until the trace leaves the snapshot.
	if len(trace.Seen) >= maxSeenEvents {
		trace.Truncated = true
		s.trim()
		return UpdateCapacity
	}

	trace.Seen = append(trace.Seen, fingerprint)
	trace.LastEventAtMS = max(trace.LastEventAtMS, event.EventTimeMS)
	switch event.Kind {
	case PromptSubmitted:
		trace.AnchorAtMS = event.EventTimeMS
	case TraceStopped:
		trace.StoppedAtMS = max(trace.StoppedAtMS, event.EventTimeMS)
	case Compacted:
		if event.CompactionPhase == "before" {
			trace.CompactBeforeMS = max(trace.CompactBeforeMS, event.EventTimeMS)
		} else {
			trace.CompactAfterMS = max(trace.CompactAfterMS, event.EventTimeMS)
		}
	default:
		action, _ := Reduce(event) // stateEventID admits only recognized tool kinds here.
		trace.Actions = append(trace.Actions, action)
		trace.trimActions()
	}
	trace.trimBytes()
	s.trim()
	if !slices.ContainsFunc(s.Traces, func(trace TraceState) bool { return trace.PromptID == promptID }) {
		return UpdateLate
	}
	return UpdateApplied
}

func stateEventID(event TraceEvent) (string, bool) {
	var identity string
	switch event.Kind {
	case ToolProposed, ToolCompleted, ToolFailed:
		id := identifier(event.ToolUseID)
		if id == "" {
			return "", false
		}
		identity = string(event.Kind) + ":" + id
	case PromptSubmitted:
		identity = string(event.Kind) // There is one user anchor per prompt ID.
	case TraceStopped:
		identity = string(event.Kind) + ":" + strconv.FormatInt(event.EventTimeMS, 10)
	case Compacted:
		if event.CompactionPhase != "before" && event.CompactionPhase != "after" {
			return "", false
		}
		identity = string(event.Kind) + ":" + event.CompactionPhase + ":" + strconv.FormatInt(event.EventTimeMS, 10)
	default:
		return "", false
	}
	sum := sha256.Sum256([]byte(identity))
	return base64.RawURLEncoding.EncodeToString(sum[:16]), true
}

func (trace *TraceState) trimActions() {
	slices.SortFunc(trace.Actions, func(a, b ActionRecord) int {
		switch {
		case a.EventTimeMS < b.EventTimeMS:
			return -1
		case a.EventTimeMS > b.EventTimeMS:
			return 1
		case a.ToolUseID != b.ToolUseID:
			return strings.Compare(a.ToolUseID, b.ToolUseID)
		case a.Kind == ToolProposed && b.Kind != ToolProposed:
			return -1
		case b.Kind == ToolProposed && a.Kind != ToolProposed:
			return 1
		default:
			return strings.Compare(string(a.Kind), string(b.Kind))
		}
	})
	routine := 0
	for _, action := range trace.Actions {
		if !priorityAction(action) {
			routine++
		}
	}
	for routine > maxRoutineActions {
		trace.dropAction(slices.IndexFunc(trace.Actions, func(action ActionRecord) bool { return !priorityAction(action) }))
		routine--
	}
}

func priorityAction(action ActionRecord) bool {
	return action.Outcome == OutcomeDenied || action.TargetClass == "credential_file"
}

func (trace *TraceState) dropAction(index int) {
	trace.Actions = slices.Delete(trace.Actions, index, index+1)
	trace.PrunedActions++
	trace.Truncated = true
}

func (trace *TraceState) trimBytes() {
	// The capped fingerprint set and scalar fields fit on their own.
	for len(trace.Actions) > 0 && stateJSONBytes(trace) > maxTraceStateBytes {
		index := slices.IndexFunc(trace.Actions, func(action ActionRecord) bool { return !priorityAction(action) })
		trace.dropAction(max(index, 0))
	}
}

func (s *SessionState) trim() {
	slices.SortFunc(s.Traces, func(a, b TraceState) int {
		switch {
		case a.LastEventAtMS < b.LastEventAtMS:
			return -1
		case a.LastEventAtMS > b.LastEventAtMS:
			return 1
		default:
			return strings.Compare(a.PromptID, b.PromptID)
		}
	})
	for len(s.Traces) > maxSessionTraces || stateJSONBytes(s) > maxSessionStateBytes {
		s.EvictedThroughMS = max(s.EvictedThroughMS, s.Traces[0].LastEventAtMS)
		s.Traces = slices.Delete(s.Traces, 0, 1)
	}
}

func stateJSONBytes(state any) int {
	// SessionState and TraceState contain only JSON-safe scalars and slices.
	encoded, _ := json.Marshal(state)
	return len(encoded)
}
