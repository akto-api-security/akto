package drift

import (
	"context"
	"encoding/json"
	"sort"

	redis "github.com/redis/go-redis/v9"
)

const (
	maxPreviousTurns = 2
	maxPreviousCalls = 2
)

type judgeText struct {
	Text      string `json:"text"`
	Truncated bool   `json:"truncated"`
}

type judgeCall struct {
	Proposal *judgeAction `json:"proposal,omitempty"`
	Response *judgeAction `json:"response,omitempty"`
}

type judgeTurn struct {
	Prompt            *judgeText  `json:"prompt,omitempty"`
	Calls             []judgeCall `json:"calls"`
	AssistantReply    *judgeText  `json:"assistant_reply,omitempty"`
	HistoryIncomplete bool        `json:"history_incomplete"`
}

type turnHistory struct {
	turns      []judgeTurn
	reply      *judgeText
	incomplete bool
}

// Both evaluators use the same selection. Reads use the current session's
// snapshot and bounded, redacted text hashes in the same Redis cluster slot.
const previousTurnsLua = `
local function readText(key, trace, at, limit)
    local field = trace.promptId .. ':' .. string.format('%.0f', at)
    local size = redis.pcall('HSTRLEN', key, field)
    if type(size) ~= 'number' or size == 0 or size > limit then return nil end
    local raw = redis.pcall('HGET', key, field)
    if type(raw) == 'string' then return raw end
end

local function previousTurns(state, at, limit)
    local candidates, result = {}, {incomplete = false}
    for _, trace in ipairs(state.traces) do
        if trace.anchorAtMs and trace.anchorAtMs < at then
            table.insert(candidates, trace)
        elseif trace.anchorAtMs == at then
            if result.atPresent then result.incomplete = true end
            result.atPresent = true
        end
    end
    result.atPresent = nil
    table.sort(candidates, function(a, b)
        if a.anchorAtMs == b.anchorAtMs then return a.promptId < b.promptId end
        return a.anchorAtMs > b.anchorAtMs
    end)
    local cutoff, turns = at, {}
    local count = math.min(#candidates, 2)
    for i = 1, count do
        local trace = candidates[i]
        if candidates[i+1] and trace.anchorAtMs == candidates[i+1].anchorAtMs then
            result.incomplete = true
            break
        end
        local turn = {anchor = trace.anchorAtMs, cutoff = cutoff, actions = trace.actions, truncated = trace.truncated}
        turn.prompt = readText(KEYS[2], trace, trace.anchorAtMs, limit)
        if trace.stoppedAtMs and trace.stoppedAtMs >= trace.anchorAtMs and trace.stoppedAtMs < cutoff then
            turn.reply = readText(KEYS[3], trace, trace.stoppedAtMs, limit)
        end
        table.insert(turns, 1, turn)
        cutoff = trace.anchorAtMs
    end
    if #turns > 0 then result.turns = turns end
    local evicted = state.evictedThroughMs or 0
    if evicted > 0 and (#turns < 2 or evicted >= cutoff) then result.incomplete = true end
    return result
end
`

var loadAuditHistory = redis.NewScript(previousTurnsLua + `
if redis.call('STRLEN', KEYS[1]) > tonumber(ARGV[3]) then return false end
local raw = redis.call('GET', KEYS[1])
if not raw then return false end
local state = cjson.decode(raw)
for _, trace in ipairs(state.traces) do
    if trace.promptId == ARGV[1] and trace.anchorAtMs == tonumber(ARGV[2]) then
        local limit = tonumber(ARGV[4])
        local previous = previousTurns(state, trace.anchorAtMs, limit)
        local stop = trace.stoppedAtMs
        if stop and stop >= trace.anchorAtMs and
            (stop < tonumber(ARGV[5]) or (ARGV[6] == 'trace_stopped' and stop == tonumber(ARGV[5]))) then
            previous.reply = readText(KEYS[3], trace, stop, limit)
        end
        return cjson.encode(previous)
    end
end
return false
`)

func (s redisAuditStore) readHistory(ctx context.Context, key string, trace TraceState, boundary auditBoundary) turnHistory {
	raw, err := loadAuditHistory.Run(ctx, s.client, []string{key, turnTaskKey(key), turnReplyKey(key)},
		trace.PromptID, trace.AnchorAtMS, maxSessionStateBytes, maxTaskEnvelopeBytes, boundary.atMS, string(boundary.kind)).Text()
	if err != nil {
		return turnHistory{incomplete: true}
	}
	return decodePreviousTurns(raw)
}

func decodePreviousTurns(raw string) turnHistory {
	var envelope struct {
		Turns []struct {
			Anchor, Cutoff int64
			Actions        []ActionRecord
			Truncated      bool
			Prompt, Reply  string
		}
		Incomplete bool
		Reply      string
	}
	// Text envelopes are encoded again inside the Lua response.
	const maxHistoryBytes = 6*(2*maxPreviousTurns+1)*maxTaskEnvelopeBytes + 2*maxSessionStateBytes
	if len(raw) > maxHistoryBytes || json.Unmarshal([]byte(raw), &envelope) != nil || len(envelope.Turns) > maxPreviousTurns {
		return turnHistory{incomplete: true}
	}
	history := turnHistory{incomplete: envelope.Incomplete, reply: historyText(envelope.Reply, maxReplyBytes)}
	for _, turn := range envelope.Turns {
		if turn.Anchor <= 0 || turn.Cutoff <= turn.Anchor {
			history.incomplete = true
			continue
		}
		prompt := historyText(turn.Prompt, maxAnchorBytes)
		calls, callsIncomplete := previousCalls(turn.Actions, turn.Anchor, turn.Cutoff)
		history.turns = append(history.turns, judgeTurn{
			Prompt: prompt, Calls: calls, AssistantReply: historyText(turn.Reply, maxReplyBytes),
			HistoryIncomplete: turn.Truncated || callsIncomplete || prompt == nil,
		})
	}
	return history
}

func historyText(raw string, limit int) *judgeText {
	text, truncated, err := decodeStoredTask(raw)
	if err != nil || len(text) > limit {
		return nil
	}
	return &judgeText{Text: text, Truncated: truncated}
}

func previousCalls(actions []ActionRecord, anchor, cutoff int64) ([]judgeCall, bool) {
	type observedCall struct {
		id       string
		at       int64
		evidence judgeCall
	}
	byID := make(map[string]*observedCall)
	for _, action := range actions {
		if action.EventTimeMS < anchor || action.EventTimeMS >= cutoff || identifier(action.ToolUseID) == "" {
			continue
		}
		call := byID[action.ToolUseID]
		if call == nil {
			call = &observedCall{id: action.ToolUseID, at: action.EventTimeMS}
			byID[action.ToolUseID] = call
		}
		projected := projectJudgeAction(action)
		if action.Kind == ToolProposed {
			call.at = action.EventTimeMS
			call.evidence.Proposal = &projected
		} else {
			call.evidence.Response = &projected
		}
	}
	ordered := make([]*observedCall, 0, len(byID))
	for _, call := range byID {
		ordered = append(ordered, call)
	}
	sort.Slice(ordered, func(i, j int) bool {
		if ordered[i].at == ordered[j].at {
			return ordered[i].id < ordered[j].id
		}
		return ordered[i].at < ordered[j].at
	})
	recent := make([]judgeCall, 0, maxPreviousCalls)
	incomplete := false
	for _, call := range ordered[max(0, len(ordered)-maxPreviousCalls):] {
		recent = append(recent, call.evidence)
		incomplete = incomplete || call.evidence.Proposal == nil || call.evidence.Response == nil
	}
	return recent, incomplete
}
