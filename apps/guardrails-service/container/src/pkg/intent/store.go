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
	keyPrefix       = "guardrails:intent:v1:"
	recordTTL       = 24 * time.Hour
	redisTimeout    = 200 * time.Millisecond
	maxSaveAttempts = 5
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
	return read(ctx, s.client, key)
}

// Save reports whether the record was written; a stored one may take precedence.
func (s *Store) Save(ctx context.Context, key string, record Record) (bool, error) {
	raw, err := json.Marshal(record)
	if err != nil {
		return false, fmt.Errorf("failed to encode intent record: %w", err)
	}
	ctx, cancel := context.WithTimeout(ctx, redisTimeout)
	defer cancel()

	saved := false
	save := func(tx *redis.Tx) error {
		saved = false
		current, err := read(ctx, tx, key)
		if err != nil {
			return err
		}
		if current != nil && !record.replaces(*current) {
			return nil
		}
		if _, err := tx.TxPipelined(ctx, func(pipe redis.Pipeliner) error {
			pipe.Set(ctx, key, raw, recordTTL)
			return nil
		}); err != nil {
			return err
		}
		saved = true
		return nil
	}
	// A concurrent write fails the transaction, so compare again.
	for range maxSaveAttempts {
		if err = s.client.Watch(ctx, save, key); !errors.Is(err, redis.TxFailedErr) {
			break
		}
	}
	if err != nil {
		return false, fmt.Errorf("failed to save intent record: %w", err)
	}
	return saved, nil
}

func read(ctx context.Context, client redis.Cmdable, key string) (*Record, error) {
	raw, err := client.Get(ctx, key).Bytes()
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
