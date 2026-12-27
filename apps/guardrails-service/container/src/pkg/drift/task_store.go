package drift

import (
	"context"
	"encoding/json"
	"errors"
	"strconv"
	"strings"
	"unicode/utf8"

	redis "github.com/redis/go-redis/v9"
)

const taskRatePerMinute = 30
const maxStoredTasks = 16
const maxTaskEnvelopeBytes = 6*maxAnchorBytes + 64

type RedisTasks struct {
	client *redis.Client
}

func NewRedisTasks(client *redis.Client) *RedisTasks {
	if client == nil {
		return nil
	}
	return &RedisTasks{client: client}
}

// The bucket's TTL uses Redis time so replicas share an account-wide budget.
var admitDriftJob = redis.NewScript(`
local n = tonumber(redis.call('GET', KEYS[1]) or '0')
if n >= tonumber(ARGV[1]) then return 0 end
if redis.call('INCR', KEYS[1]) == 1 then redis.call('EXPIRE', KEYS[1], 60) end
return 1
`)

// The bounded task hash uses the snapshot key as its Redis hash tag. Both keys
// therefore hash to the same cluster slot even though v1 snapshots lack a tag.
// Publication verifies the anchor and prunes tasks for evicted traces.
var saveTask = redis.NewScript(`
local ttl = redis.call('PTTL', KEYS[1])
if ttl < 1 then return 0 end
if redis.call('STRLEN', KEYS[1]) > tonumber(ARGV[4]) then return redis.error_reply('DRIFT_STATE_TOO_LARGE') end
local state = cjson.decode(redis.call('GET', KEYS[1]))
local field = ARGV[1] .. ':' .. ARGV[2]
local reply = ARGV[6] == 'reply'
local active, anchored = {}, {}
for _, trace in ipairs(state.traces) do
    if trace.anchorAtMs and (not reply or (trace.stoppedAtMs and trace.stoppedAtMs >= trace.anchorAtMs)) then
        table.insert(anchored, trace)
    end
end
table.sort(anchored, function(a, b)
    if a.anchorAtMs == b.anchorAtMs then return a.promptId < b.promptId end
    return a.anchorAtMs > b.anchorAtMs
end)
for i = 1, math.min(#anchored, tonumber(ARGV[5])) do
    local trace = anchored[i]
    local at = reply and trace.stoppedAtMs or trace.anchorAtMs
    active[trace.promptId .. ':' .. string.format('%.0f', at)] = true
end
if not active[field] then return 0 end
if redis.call('HLEN', KEYS[2]) > tonumber(ARGV[5]) then return redis.error_reply('DRIFT_TASK_TOO_LARGE') end
if redis.call('HEXISTS', KEYS[2], field) == 1 then return 2 end
for _, old in ipairs(redis.call('HKEYS', KEYS[2])) do
    if not active[old] then redis.call('HDEL', KEYS[2], old) end
end
redis.call('HSET', KEYS[2], field, ARGV[3])
redis.call('PEXPIRE', KEYS[2], ttl)
return 1
`)

func (s *RedisTasks) admitTask(ctx context.Context, account int) (bool, error) {
	ctx, cancel := context.WithTimeout(ctx, stateTimeout)
	defer cancel()
	result, err := admitDriftJob.Run(ctx, s.client, []string{"guardrails:drift:task-rate:v1:" + strconv.Itoa(account)}, taskRatePerMinute).Int()
	return result == 1, err
}

func (s *RedisTasks) admitReply(ctx context.Context, account int) (bool, error) {
	ctx, cancel := context.WithTimeout(ctx, stateTimeout)
	defer cancel()
	result, err := admitDriftJob.Run(ctx, s.client, []string{"guardrails:drift:reply-rate:v1:" + strconv.Itoa(account)}, taskRatePerMinute).Int()
	return result == 1, err
}

func (s *RedisTasks) admitJudge(ctx context.Context, account int) (bool, error) {
	ctx, cancel := context.WithTimeout(ctx, stateTimeout)
	defer cancel()
	result, err := admitDriftJob.Run(ctx, s.client, []string{"guardrails:drift:judge-rate:v1:" + strconv.Itoa(account)}, judgeRatePerMinute).Int()
	return result == 1, err
}

func (s *RedisTasks) save(ctx context.Context, account int, sessionID string, event TraceEvent, task string, truncated bool) (string, error) {
	key := stateKey(account, event.Source, sessionID)
	_, _, limit := captureText(event)
	if key == "" || identifier(event.PromptID) == "" || event.EventTimeMS <= 0 ||
		strings.TrimSpace(task) == "" || len(task) > limit || !utf8.ValidString(task) {
		return "", errors.New("invalid redacted task publication")
	}
	envelope, err := json.Marshal(struct {
		Task      string `json:"task"`
		Truncated bool   `json:"task_truncated"`
	}{Task: task, Truncated: truncated})
	if err != nil || len(envelope) > maxTaskEnvelopeBytes {
		return "", errors.New("invalid redacted task envelope")
	}
	ctx, cancel := context.WithTimeout(ctx, stateTimeout)
	defer cancel()
	textKey, kind := turnTaskKey(key), "task"
	if event.Kind == TraceStopped {
		textKey, kind = turnReplyKey(key), "reply"
	}
	result, err := saveTask.Run(ctx, s.client, []string{key, textKey},
		event.PromptID, event.EventTimeMS, envelope, maxSessionStateBytes, maxStoredTasks, kind).Int()
	if err != nil {
		return "", err
	}
	switch result {
	case 0:
		return "anchor_unavailable", nil
	case 1:
		return "stored", nil
	case 2:
		return "already_present", nil
	default:
		return "", errors.New("unexpected task write result")
	}
}

func turnTaskKey(sessionKey string) string {
	return "guardrails:drift:task:v1:{" + sessionKey + "}"
}

func turnReplyKey(sessionKey string) string {
	return "guardrails:drift:reply:v1:{" + sessionKey + "}"
}

// Read the trace and its anchor-specific task in a single Redis invocation.
// The proposed call can arrive while a different trace is receiving updates.
var loadGateContext = redis.NewScript(previousTurnsLua + `
if redis.call('STRLEN', KEYS[1]) > tonumber(ARGV[3]) then return redis.error_reply('DRIFT_STATE_TOO_LARGE') end
local snapshot = redis.call('GET', KEYS[1])
if not snapshot then return {'trace_unavailable', '', 0, 0, '[]', 0} end
local state = cjson.decode(snapshot)
local at = tonumber(ARGV[2])
local limit = tonumber(ARGV[5])
for _, trace in ipairs(state.traces) do
    if trace.promptId == ARGV[1] then
        local denial = 0
        local historyGap = trace.truncated and 1 or 0
        local history = {}
        local windowGap = 0
        local actions = trace.actions or {}
        for i = #actions, 1, -1 do
            local action = actions[i]
            local actionAt = action.eventTimeMs or 0
            if actionAt > 0 and actionAt <= at and action.toolUseId ~= ARGV[6] then
                if action.outcome == 'denied' then denial = 1 end
                if limit > 0 then
                    if actionAt < at and #history < limit then
                        table.insert(history, 1, {
                            kind = action.kind, tool = action.tool, mcpServer = action.mcpServer,
                            isMcp = action.isMcp, operation = action.operation,
                            targetClass = action.targetClass, outcome = action.outcome,
                            signals = action.signals
                        })
                    else
                        windowGap = 1
                    end
                end
            end
        end
        if not trace.anchorAtMs or trace.anchorAtMs > at then return {'anchor_unavailable', '', denial, historyGap, '[]', 0} end
        local field = ARGV[1] .. ':' .. string.format('%.0f', trace.anchorAtMs)
        if redis.call('HSTRLEN', KEYS[2], field) > tonumber(ARGV[4]) then return redis.error_reply('DRIFT_TASK_TOO_LARGE') end
        local task = redis.call('HGET', KEYS[2], field)
        if not task then return {'task_unavailable', '', denial, historyGap, '[]', 0} end
        local previous = previousTurns(state, trace.anchorAtMs, tonumber(ARGV[4]))
        return {'ready', task, denial, historyGap, #history > 0 and cjson.encode(history) or '[]', windowGap, cjson.encode(previous)}
    end
end
return {'trace_unavailable', '', 0, 0, '[]', 0}
`)

func (s *RedisTasks) readGateContext(ctx context.Context, account int, sessionID string, event TraceEvent) (gateContext, error) {
	key := stateKey(account, event.Source, sessionID)
	data, err := loadGateContext.Run(ctx, s.client, []string{key, turnTaskKey(key), turnReplyKey(key)},
		event.PromptID, event.EventTimeMS, maxSessionStateBytes, maxTaskEnvelopeBytes, maxJudgeHistory, event.ToolUseID).Slice()
	if err != nil {
		return gateContext{}, err
	}
	return decodeGateContext(data)
}

func decodeGateContext(data []any) (gateContext, error) {
	if len(data) != 6 && len(data) != 7 {
		return gateContext{}, ErrStateCorrupt
	}
	status, statusOK := data[0].(string)
	raw, taskOK := data[1].(string)
	denial, denialOK := data[2].(int64)
	gap, gapOK := data[3].(int64)
	history, historyOK := data[4].(string)
	windowGap, windowGapOK := data[5].(int64)
	if !statusOK || !taskOK || !denialOK || !gapOK || !historyOK || !windowGapOK ||
		denial < 0 || denial > 1 || gap < 0 || gap > 1 || windowGap < 0 || windowGap > 1 {
		return gateContext{}, ErrStateCorrupt
	}
	facts := gateContext{taskStatus: status, priorDenial: denial == 1, historyGap: gap == 1}
	switch status {
	case "trace_unavailable", "anchor_unavailable", "task_unavailable":
		return facts, nil
	case "ready":
		if len(data) != 7 {
			return gateContext{}, ErrStateCorrupt
		}
		task, truncated, err := decodeStoredTask(raw)
		if err != nil {
			return gateContext{}, err
		}
		facts.task, facts.taskTruncated = task, truncated
		if history != "[]" && (len(history) > maxTraceStateBytes ||
			json.Unmarshal([]byte(history), &facts.history) != nil || facts.history == nil || len(facts.history) > maxJudgeHistory) {
			return gateContext{}, ErrStateCorrupt
		}
		facts.windowGap = windowGap == 1
		rawPrevious, ok := data[6].(string)
		if !ok {
			return gateContext{}, ErrStateCorrupt
		}
		facts.previous = decodePreviousTurns(rawPrevious)
		return facts, nil
	default:
		return gateContext{}, ErrStateCorrupt
	}
}

func decodeStoredTask(raw string) (string, bool, error) {
	var envelope struct {
		Task      string `json:"task"`
		Truncated *bool  `json:"task_truncated"`
	}
	if len(raw) > maxTaskEnvelopeBytes || !utf8.ValidString(raw) ||
		json.Unmarshal([]byte(raw), &envelope) != nil || envelope.Truncated == nil ||
		strings.TrimSpace(envelope.Task) == "" || len(envelope.Task) > maxAnchorBytes {
		return "", false, ErrStateCorrupt
	}
	return envelope.Task, *envelope.Truncated, nil
}
