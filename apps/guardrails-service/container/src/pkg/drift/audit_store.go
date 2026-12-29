package drift

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"strconv"
	"time"

	redis "github.com/redis/go-redis/v9"
)

const auditRedisTimeout = 100 * time.Millisecond

type auditBoundary struct {
	kind     EventKind
	source   string
	promptID string
	atMS     int64
}

// selectAuditTrace uses source event time. Stop identifies an exact turn.
// A new anchor can close only its unambiguous predecessor in this session.
func selectAuditTrace(state SessionState, boundary auditBoundary) (TraceState, string) {
	var previous TraceState
	var boundaryPresent, ambiguous bool
	for _, trace := range state.Traces {
		if boundary.kind == TraceStopped && trace.PromptID != boundary.promptID {
			continue
		}
		if trace.PromptID == boundary.promptID {
			if boundary.kind == TraceStopped {
				if trace.AnchorAtMS == 0 || trace.AnchorAtMS > boundary.atMS || trace.StoppedAtMS != boundary.atMS {
					return TraceState{}, "boundary_unavailable"
				}
				if trace.LastEventAtMS > boundary.atMS {
					return TraceState{}, "trace_continued"
				}
				return trace, "ready"
			}
			boundaryPresent = trace.AnchorAtMS == boundary.atMS
			continue
		}
		switch {
		case trace.AnchorAtMS == boundary.atMS:
			return TraceState{}, "boundary_ambiguous"
		case trace.AnchorAtMS > previous.AnchorAtMS && trace.AnchorAtMS < boundary.atMS:
			previous, ambiguous = trace, false
		case trace.AnchorAtMS != 0 && trace.AnchorAtMS == previous.AnchorAtMS:
			ambiguous = true
		}
	}
	switch {
	case !boundaryPresent:
		return TraceState{}, "boundary_unavailable"
	case ambiguous:
		return TraceState{}, "boundary_ambiguous"
	case previous.AnchorAtMS == 0:
		if state.EvictedThroughMS != 0 {
			return TraceState{}, "trace_unavailable"
		}
		return TraceState{}, "no_predecessor"
	case state.EvictedThroughMS >= previous.AnchorAtMS:
		return TraceState{}, "trace_unavailable"
	default:
		return previous, "ready"
	}
}

type redisAuditStore struct {
	client *redis.Client
}

func (s redisAuditStore) load(ctx context.Context, key string, boundary auditBoundary) (judgeInput, string, string) {
	ctx, cancel := context.WithTimeout(ctx, auditRedisTimeout)
	defer cancel()
	raw, err := (redisSnapshots{client: s.client}).load(ctx, key)
	if errors.Is(err, redis.Nil) {
		return judgeInput{}, "", "trace_unavailable"
	}
	if err != nil {
		return judgeInput{}, "", "trace_read_error"
	}
	var state SessionState
	if json.Unmarshal([]byte(raw), &state) != nil || !validSnapshot(state) {
		return judgeInput{}, "", "trace_corrupt"
	}
	trace, status := selectAuditTrace(state, boundary)
	if status != "ready" {
		return judgeInput{}, "", status
	}
	input := projectAuditInput(trace, boundary)
	if len(input.Actions) == 0 {
		return judgeInput{}, "", "evidence_unavailable"
	}
	field := trace.PromptID + ":" + strconv.FormatInt(trace.AnchorAtMS, 10)
	task, err := s.client.HGet(ctx, turnTaskKey(key), field).Result()
	if errors.Is(err, redis.Nil) {
		return judgeInput{}, "", "task_unavailable"
	}
	if err != nil {
		return judgeInput{}, "", "task_read_error"
	}
	input.Task, input.PromptTruncated, err = decodeStoredTask(task)
	if err != nil {
		return judgeInput{}, "", "invalid_task"
	}
	history := s.readHistory(ctx, key, trace, boundary)
	input.PriorTurns, input.PriorTurnsIncomplete, input.AssistantReply = history.turns, history.incomplete, history.reply
	return input, field, "ready"
}

// Both keys share the account slot. A duplicate boundary spends no quota.
// Keep only an attempt marker. Results are not reused across traces.
var claimAuditJob = redis.NewScript(`
if redis.call('EXISTS', KEYS[1]) == 1 then return 0 end
local n = tonumber(redis.call('GET', KEYS[2]) or '0')
if n >= tonumber(ARGV[1]) then return -1 end
if redis.call('INCR', KEYS[2]) == 1 then redis.call('EXPIRE', KEYS[2], 60) end
redis.call('SET', KEYS[1], '1', 'EX', ARGV[2])
return 1
`)

func (s redisAuditStore) claim(ctx context.Context, account int, key, anchor string) string {
	ctx, cancel := context.WithTimeout(ctx, auditRedisTimeout)
	defer cancel()
	slot := "{" + strconv.Itoa(account) + "}"
	id := sha256.Sum256([]byte(key + "\x00" + anchor))
	keys := []string{
		"guardrails:drift:audit:v1:" + slot + ":" + hex.EncodeToString(id[:]),
		"guardrails:drift:audit-rate:v1:" + slot,
	}
	n, err := claimAuditJob.Run(ctx, s.client, keys, auditRatePerMinute, int64(stateTTL/time.Second)).Int()
	if err != nil {
		return "claim_error"
	}
	switch n {
	case 0:
		return "already_attempted"
	case -1:
		return "rate_limited"
	case 1:
		return "claimed"
	default:
		return "claim_error"
	}
}
