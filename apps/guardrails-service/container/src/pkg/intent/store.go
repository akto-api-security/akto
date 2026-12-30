package intent

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"time"

	redis "github.com/redis/go-redis/v9"
)

const (
	keyPrefix    = "guardrails:intent:v1:"
	recordTTL    = 24 * time.Hour
	redisTimeout = 200 * time.Millisecond
)

type Store struct {
	client *redis.Client
}

// NewStore returns nil without Redis, which turns first-prompt evaluation off.
func NewStore(client *redis.Client) *Store {
	if client == nil {
		return nil
	}
	return &Store{client: client}
}

// Key omits the agent: its MCP tool calls arrive under the MCP server's host.
func Key(accountID, conversationID string) string {
	return keyPrefix + accountID + ":" + conversationID
}

// Get returns nil, nil when the conversation has no record.
func (s *Store) Get(ctx context.Context, key string) (*Record, error) {
	ctx, cancel := context.WithTimeout(ctx, redisTimeout)
	defer cancel()
	raw, err := s.client.Get(ctx, key).Bytes()
	if errors.Is(err, redis.Nil) {
		return nil, nil
	}
	if err != nil {
		return nil, fmt.Errorf("failed to read intent record: %w", err)
	}
	var record Record
	if err := json.Unmarshal(raw, &record); err != nil {
		return nil, fmt.Errorf("failed to parse intent record: %w", err)
	}
	return &record, nil
}

// Decide and write atomically in one round trip, even when many workers race.
// Keep the earliest settled prompt. Until one settles, keep the latest rejection.
// Compare Unix milliseconds and store the original JSON without re-encoding it.
var saveRecord = redis.NewScript(`
local current = redis.call('GET', KEYS[1])
if current then
    local stored = cjson.decode(current)
    local storedSettled = stored.status == ARGV[4] or stored.status == ARGV[5]
    local incomingSettled = ARGV[2] == ARGV[4] or ARGV[2] == ARGV[5]
    local createdAt = tonumber(ARGV[3])
    if storedSettled then
        if not incomingSettled or createdAt >= stored.createdAt then return 0 end
    elseif not incomingSettled and createdAt < stored.createdAt then
        return 0
    end
end
redis.call('SET', KEYS[1], ARGV[1], 'EX', ARGV[6])
return 1
`)

// Save reports whether the record was written; a stored one may take precedence.
func (s *Store) Save(ctx context.Context, key string, record Record) (bool, error) {
	raw, err := json.Marshal(record)
	if err != nil {
		return false, fmt.Errorf("failed to encode intent record: %w", err)
	}
	ctx, cancel := context.WithTimeout(ctx, redisTimeout)
	defer cancel()

	written, err := saveRecord.Run(ctx, s.client, []string{key},
		raw, record.Status, record.CreatedAt, StatusAccepted, StatusUnverified, int64(recordTTL/time.Second)).Int()
	if err != nil {
		return false, fmt.Errorf("failed to save intent record: %w", err)
	}
	return written == 1, nil
}
