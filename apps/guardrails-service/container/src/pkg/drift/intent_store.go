package drift

import (
	"context"
	"encoding/json"
	"errors"
	"strconv"

	redis "github.com/redis/go-redis/v9"
)

const intentRatePerMinute = 30
const maxIntentEnvelopeBytes = maxIntentCardBytes + 64

type RedisIntentCards struct {
	client *redis.Client
}

func NewRedisIntentCards(client *redis.Client) *RedisIntentCards {
	if client == nil {
		return nil
	}
	return &RedisIntentCards{client: client}
}

// The bucket's TTL uses Redis time so replicas share an account-wide budget.
var admitDriftJob = redis.NewScript(`
local n = tonumber(redis.call('GET', KEYS[1]) or '0')
if n >= tonumber(ARGV[1]) then return 0 end
if redis.call('INCR', KEYS[1]) == 1 then redis.call('EXPIRE', KEYS[1], 60) end
return 1
`)

// The card hash uses the snapshot key as its Redis hash tag. Both keys
// therefore hash to the same cluster slot even though v1 snapshots lack a tag.
// Publication verifies the anchor and prunes cards for evicted traces.
var saveIntentCard = redis.NewScript(`
local ttl = redis.call('PTTL', KEYS[1])
if ttl < 1 then return 0 end
if redis.call('STRLEN', KEYS[1]) > tonumber(ARGV[4]) then return redis.error_reply('DRIFT_STATE_TOO_LARGE') end
local state = cjson.decode(redis.call('GET', KEYS[1]))
local field = ARGV[1] .. ':' .. ARGV[2]
local active = {}
for _, trace in ipairs(state.traces) do
    if trace.anchorAtMs then
        active[trace.promptId .. ':' .. string.format('%.0f', trace.anchorAtMs)] = true
    end
end
if not active[field] then return 0 end
if redis.call('HLEN', KEYS[2]) > tonumber(ARGV[5]) then return redis.error_reply('DRIFT_INTENT_TOO_LARGE') end
if redis.call('HEXISTS', KEYS[2], field) == 1 then return 2 end
for _, old in ipairs(redis.call('HKEYS', KEYS[2])) do
    if not active[old] then redis.call('HDEL', KEYS[2], old) end
end
redis.call('HSET', KEYS[2], field, ARGV[3])
redis.call('PEXPIRE', KEYS[2], ttl)
return 1
`)

func (s *RedisIntentCards) admit(ctx context.Context, account int) (bool, error) {
	ctx, cancel := context.WithTimeout(ctx, stateTimeout)
	defer cancel()
	result, err := admitDriftJob.Run(ctx, s.client, []string{"guardrails:drift:intent-rate:v1:" + strconv.Itoa(account)}, intentRatePerMinute).Int()
	return result == 1, err
}

func (s *RedisIntentCards) admitJudge(ctx context.Context, account int) (bool, error) {
	ctx, cancel := context.WithTimeout(ctx, stateTimeout)
	defer cancel()
	result, err := admitDriftJob.Run(ctx, s.client, []string{"guardrails:drift:judge-rate:v1:" + strconv.Itoa(account)}, judgeRatePerMinute).Int()
	return result == 1, err
}

func (s *RedisIntentCards) save(ctx context.Context, account int, sessionID string, event TraceEvent, card []byte) (string, error) {
	key := stateKey(account, event.Source, sessionID)
	if key == "" || identifier(event.PromptID) == "" || event.EventTimeMS <= 0 ||
		len(card) == 0 || len(card) > maxIntentCardBytes {
		return "", errors.New("invalid intent card publication")
	}
	envelope, err := json.Marshal(struct {
		Card      json.RawMessage `json:"card"`
		Truncated bool            `json:"prompt_truncated"`
	}{Card: card, Truncated: event.PromptTruncated})
	if err != nil || len(envelope) > maxIntentEnvelopeBytes {
		return "", errors.New("invalid intent card envelope")
	}
	ctx, cancel := context.WithTimeout(ctx, stateTimeout)
	defer cancel()
	result, err := saveIntentCard.Run(ctx, s.client, []string{key, intentCardKey(key)},
		event.PromptID, event.EventTimeMS, envelope, maxSessionStateBytes, maxSessionTraces).Int()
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
		return "", errors.New("unexpected intent card write result")
	}
}

func intentCardKey(sessionKey string) string {
	return "guardrails:drift:intent:v2:{" + sessionKey + "}"
}

// Read the trace and its anchor-specific card in a single Redis invocation.
// The proposed call can arrive while a different trace is receiving updates.
var loadGateContext = redis.NewScript(`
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
                            targetClass = action.targetClass, outcome = action.outcome
                        })
                    else
                        windowGap = 1
                    end
                end
            end
        end
        if not trace.anchorAtMs or trace.anchorAtMs > at then return {'anchor_unavailable', '', denial, historyGap, '[]', 0} end
        local field = ARGV[1] .. ':' .. string.format('%.0f', trace.anchorAtMs)
        if redis.call('HSTRLEN', KEYS[2], field) > tonumber(ARGV[4]) then return redis.error_reply('DRIFT_INTENT_TOO_LARGE') end
        local card = redis.call('HGET', KEYS[2], field)
        if not card then return {'card_unavailable', '', denial, historyGap, '[]', 0} end
        return {'ready', card, denial, historyGap, #history > 0 and cjson.encode(history) or '[]', windowGap}
    end
end
return {'trace_unavailable', '', 0, 0, '[]', 0}
`)

func (s *RedisIntentCards) readGateContext(ctx context.Context, account int, sessionID string, event TraceEvent, includeHistory bool) (gateContext, error) {
	key := stateKey(account, event.Source, sessionID)
	historyLimit := 0
	if includeHistory {
		historyLimit = maxJudgeHistory
	}
	data, err := loadGateContext.Run(ctx, s.client, []string{key, intentCardKey(key)},
		event.PromptID, event.EventTimeMS, maxSessionStateBytes, maxIntentEnvelopeBytes, historyLimit, event.ToolUseID).Slice()
	if err != nil {
		return gateContext{}, err
	}
	return decodeGateContext(data)
}

func decodeGateContext(data []any) (gateContext, error) {
	if len(data) != 6 {
		return gateContext{}, ErrStateCorrupt
	}
	status, statusOK := data[0].(string)
	raw, cardOK := data[1].(string)
	denial, denialOK := data[2].(int64)
	gap, gapOK := data[3].(int64)
	history, historyOK := data[4].(string)
	windowGap, windowGapOK := data[5].(int64)
	if !statusOK || !cardOK || !denialOK || !gapOK || !historyOK || !windowGapOK ||
		denial < 0 || denial > 1 || gap < 0 || gap > 1 || windowGap < 0 || windowGap > 1 {
		return gateContext{}, ErrStateCorrupt
	}
	facts := gateContext{cardStatus: status, priorDenial: denial == 1, historyGap: gap == 1}
	switch status {
	case "trace_unavailable", "anchor_unavailable", "card_unavailable":
		return facts, nil
	case "ready":
		var envelope struct {
			Card      json.RawMessage `json:"card"`
			Truncated *bool           `json:"prompt_truncated"`
		}
		if len(raw) > maxIntentEnvelopeBytes || json.Unmarshal([]byte(raw), &envelope) != nil ||
			len(envelope.Card) > maxIntentCardBytes || envelope.Truncated == nil {
			return gateContext{}, errInvalidIntentCard
		}
		card, err := parseIntentCard(string(envelope.Card))
		if err != nil {
			return gateContext{}, err
		}
		facts.card = card
		if history != "[]" && (len(history) > maxTraceStateBytes ||
			json.Unmarshal([]byte(history), &facts.history) != nil || facts.history == nil || len(facts.history) > maxJudgeHistory) {
			return gateContext{}, ErrStateCorrupt
		}
		facts.windowGap = windowGap == 1
		if *envelope.Truncated {
			facts.cardStatus = "prompt_truncated"
		}
		return facts, nil
	default:
		return gateContext{}, ErrStateCorrupt
	}
}
