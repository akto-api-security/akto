package drift

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"strconv"
	"strings"
	"time"

	redis "github.com/redis/go-redis/v9"
	"go.uber.org/zap"
)

const (
	stateKeyPrefix = "guardrails:drift:v1:"
	stateTTL       = 24 * time.Hour
	maxFutureSkew  = 5 * time.Minute
	stateTimeout   = 12 * time.Millisecond
	maxCASAttempts = 3
)

var (
	ErrStateConflict = errors.New("trace state contention")
	ErrStateCorrupt  = errors.New("invalid trace state")
)

type snapshotBackend interface {
	load(context.Context, string) (string, error)
	compareAndSet(context.Context, string, string, []byte) (bool, error)
}

type StateStore struct {
	backend snapshotBackend
}

// NewRedisStateStore reuses the shared client with socket context deadlines
// enabled by guardcache. A nil client leaves persistence unconfigured.
func NewRedisStateStore(client *redis.Client) *StateStore {
	if client == nil {
		return nil
	}
	return &StateStore{backend: redisSnapshots{client: client}}
}

// Record persists the bounded projection using optimistic concurrency. The
// compare-and-set guards the exact snapshot used by Apply, including a miss.
func (s *StateStore) Record(ctx context.Context, account int, sessionID string, event TraceEvent, receivedAt time.Time) (UpdateStatus, error) {
	key := stateKey(account, event.Source, sessionID)
	if key == "" || identifier(event.PromptID) == "" || event.EventTimeMS <= 0 {
		return UpdateUncorrelated, nil
	}
	if _, ok := stateEventID(event); !ok {
		return UpdateUncorrelated, nil
	}
	if event.EventTimeMS < receivedAt.Add(-stateTTL).UnixMilli() ||
		event.EventTimeMS > receivedAt.Add(maxFutureSkew).UnixMilli() {
		return UpdateInvalidTime, nil
	}

	ctx, cancel := context.WithDeadline(ctx, receivedAt.Add(stateTimeout))
	defer cancel()
	for i := 0; i < maxCASAttempts; i++ {
		if err := ctx.Err(); err != nil {
			return "", err
		}
		previous, err := s.backend.load(ctx, key)
		if err != nil && !errors.Is(err, redis.Nil) {
			return "", err
		}
		var state SessionState
		if err == nil {
			if len(previous) > maxSessionStateBytes || json.Unmarshal([]byte(previous), &state) != nil || !validSnapshot(state) {
				return "", ErrStateCorrupt
			}
		}
		status := state.Apply(event)
		if status == UpdateDuplicate || status == UpdateUncorrelated {
			return status, nil
		}
		next, err := json.Marshal(state)
		if err != nil {
			return "", err
		}
		if len(next) > maxSessionStateBytes {
			return "", ErrStateCorrupt
		}
		if string(next) == previous {
			return status, nil
		}
		written, err := s.backend.compareAndSet(ctx, key, previous, next)
		if err != nil {
			return "", err
		}
		if written {
			return status, nil
		}
	}
	return "", ErrStateConflict
}

func validSnapshot(state SessionState) bool {
	if len(state.Traces) == 0 || len(state.Traces) > maxSessionTraces {
		return false
	}
	for _, trace := range state.Traces {
		if identifier(trace.PromptID) == "" || trace.LastEventAtMS <= 0 || len(trace.Seen) == 0 || len(trace.Seen) > maxSeenEvents {
			return false
		}
	}
	return true
}

func stateKey(account int, connector, sessionID string) string {
	if account <= 0 || identifier(connector) == "" || identifier(sessionID) == "" {
		return ""
	}
	digest := sha256.Sum256([]byte(strconv.Itoa(account) + "\x00" + connector + "\x00" + sessionID))
	return stateKeyPrefix + hex.EncodeToString(digest[:])
}

// LogRefs ties the log lines of one turn, and of one tool call, together. The
// digests let a verdict be traced to its events without logging session IDs.
func LogRefs(account int, sessionID string, event TraceEvent) []zap.Field {
	key, promptID := stateKey(account, event.Source, sessionID), identifier(event.PromptID)
	if key == "" || promptID == "" {
		return nil
	}
	ref := func(parts ...string) string {
		digest := sha256.Sum256([]byte(strings.Join(parts, "\x00")))
		return hex.EncodeToString(digest[:8])
	}
	fields := []zap.Field{zap.String("trace_ref", ref(key, promptID))}
	if id := identifier(event.ToolUseID); id != "" {
		fields = append(fields, zap.String("call_ref", ref(key, promptID, id)))
	}
	return fields
}

type redisSnapshots struct {
	client *redis.Client
}

var loadDriftSnapshot = redis.NewScript(`
if redis.call('STRLEN', KEYS[1]) > tonumber(ARGV[1]) then return redis.error_reply('DRIFT_STATE_TOO_LARGE') end
return redis.call('GET', KEYS[1]) or false
`)

var writeDriftSnapshot = redis.NewScript(`
local limit = tonumber(ARGV[4])
if redis.call('STRLEN', KEYS[1]) > limit then return 0 end
local previous = redis.call('GET', KEYS[1])
if previous ~= false and (ARGV[1] == '' or previous ~= ARGV[1]) then return 0 end
if previous == false and ARGV[1] ~= '' then return 0 end
redis.call('SET', KEYS[1], ARGV[2], 'EX', ARGV[3])
return 1
`)

func (b redisSnapshots) load(ctx context.Context, key string) (string, error) {
	value, err := loadDriftSnapshot.Run(ctx, b.client, []string{key}, maxSessionStateBytes).Text()
	if redis.HasErrorPrefix(err, "DRIFT_STATE_TOO_LARGE") {
		return "", ErrStateCorrupt
	}
	return value, err
}

func (b redisSnapshots) compareAndSet(ctx context.Context, key, previous string, next []byte) (bool, error) {
	n, err := writeDriftSnapshot.Run(ctx, b.client, []string{key}, previous, next, int64(stateTTL/time.Second), maxSessionStateBytes).Int()
	if err != nil {
		return false, fmt.Errorf("compare and set trace state: %w", err)
	}
	return n == 1, nil
}
