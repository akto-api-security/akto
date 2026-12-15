package drift

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"testing"
	"time"

	redis "github.com/redis/go-redis/v9"
)

type memorySnapshots struct {
	data     map[string]string
	loads    int
	writes   int
	conflict func(string) bool
	loadErr  error
}

func (m *memorySnapshots) load(_ context.Context, key string) (string, error) {
	m.loads++
	if m.loadErr != nil {
		return "", m.loadErr
	}
	if value, ok := m.data[key]; ok {
		return value, nil
	}
	return "", redis.Nil
}

func (m *memorySnapshots) compareAndSet(_ context.Context, key, previous string, next []byte) (bool, error) {
	m.writes++
	if m.conflict != nil && m.conflict(key) {
		return false, nil
	}
	if m.data[key] != previous {
		return false, nil
	}
	m.data[key] = string(next)
	return true, nil
}

func TestStateStoreReappliesOnCompetingWrite(t *testing.T) {
	backend := &memorySnapshots{data: make(map[string]string)}
	store := &StateStore{backend: backend}
	now := time.Now()
	received := now.Add(time.Second) // Leave room for a slow test scheduler.
	anchor := TraceEvent{Source: "cursor", PromptID: "trace", Kind: PromptSubmitted, EventTimeMS: now.UnixMilli(), Prompt: "raw user prompt"}
	other := TraceEvent{Source: "cursor", PromptID: "trace", ToolUseID: "parallel", Kind: ToolProposed, EventTimeMS: now.UnixMilli(), ToolName: "read"}
	backend.conflict = func(key string) bool {
		backend.conflict = nil
		var state SessionState
		if got := state.Apply(other); got != UpdateApplied {
			t.Fatal(got)
		}
		next, err := json.Marshal(state)
		if err != nil {
			t.Fatal(err)
		}
		backend.data[key] = string(next)
		return true
	}

	ctx := context.Background()
	if got, err := store.Record(ctx, 42, "session", anchor, received); got != UpdateApplied || err != nil {
		t.Fatalf("Record() = %q, %v", got, err)
	}
	key := stateKey(42, "cursor", "session")
	raw := backend.data[key]
	var state SessionState
	if err := json.Unmarshal([]byte(raw), &state); err != nil || len(state.Traces) != 1 ||
		len(state.Traces[0].Actions) != 1 || state.Traces[0].Actions[0].ToolUseID != "parallel" ||
		state.Traces[0].AnchorAtMS != anchor.EventTimeMS {
		t.Fatalf("concurrent update lost: state=%+v, err=%v", state, err)
	}
	if strings.Contains(raw, anchor.Prompt) {
		t.Fatal("raw prompt reached persistence")
	}
	if got, err := store.Record(ctx, 42, "session", anchor, received); got != UpdateDuplicate || err != nil ||
		backend.writes != 2 || backend.data[key] != raw {
		t.Fatalf("retry changed the snapshot: %q, %v; writes=%d", got, err, backend.writes)
	}
}

func TestStateStoreTenantNamespaceAndEventTime(t *testing.T) {
	backend := &memorySnapshots{data: make(map[string]string)}
	store := &StateStore{backend: backend}
	now := time.Now()
	received := now.Add(time.Second)
	event := TraceEvent{Source: "cursor", PromptID: "trace", Kind: PromptSubmitted, EventTimeMS: now.UnixMilli()}
	ctx := context.Background()
	if got, err := store.Record(ctx, 0, "session", event, received); got != UpdateUncorrelated || err != nil {
		t.Fatalf("missing account: %q, %v", got, err)
	}
	for _, stamp := range []time.Time{received.Add(maxFutureSkew + time.Millisecond), received.Add(-stateTTL - time.Millisecond)} {
		event.EventTimeMS = stamp.UnixMilli()
		if got, err := store.Record(ctx, 42, "session", event, received); got != UpdateInvalidTime || err != nil {
			t.Fatalf("skewed event: %q, %v", got, err)
		}
	}
	if backend.loads != 0 || backend.writes != 0 {
		t.Fatal("invalid event reached Redis")
	}
	event.EventTimeMS = now.UnixMilli()
	for _, item := range []struct {
		account int
		source  string
		session string
	}{{42, "cursor", "session"}, {43, "cursor", "session"}, {42, "codex_cli", "session"}, {42, "cursor", "other-session"}} {
		event.Source = item.source
		if got, err := store.Record(ctx, item.account, item.session, event, received); got != UpdateApplied || err != nil {
			t.Fatalf("partition %v: %q, %v", item, got, err)
		}
	}
	if len(backend.data) != 4 {
		t.Fatal("different scopes shared a snapshot")
	}
	for key := range backend.data {
		if !strings.HasPrefix(key, stateKeyPrefix) || strings.Contains(key, "session") {
			t.Fatalf("Redis key leaks session ID or lacks schema prefix: %q", key)
		}
	}
}

func TestStateStorePreservesDataOnFailures(t *testing.T) {
	now := time.Now()
	received := now.Add(time.Second)
	event := TraceEvent{Source: "cursor", PromptID: "trace", Kind: PromptSubmitted, EventTimeMS: now.UnixMilli()}
	key := stateKey(42, "cursor", "session")
	for _, value := range []string{"", "null", "{}", `{"traces":[{}]}`, strings.Repeat(" ", maxSessionStateBytes+1)} {
		backend := &memorySnapshots{data: map[string]string{key: value}}
		store := &StateStore{backend: backend}
		if _, err := store.Record(context.Background(), 42, "session", event, received); !errors.Is(err, ErrStateCorrupt) ||
			backend.writes != 0 || backend.data[key] != value {
			t.Fatalf("corrupt data changed: writes=%d err=%v", backend.writes, err)
		}
	}

	backend := &memorySnapshots{data: make(map[string]string), conflict: func(string) bool { return true }}
	store := &StateStore{backend: backend}
	if _, err := store.Record(context.Background(), 42, "session", event, received); !errors.Is(err, ErrStateConflict) ||
		backend.writes != maxCASAttempts || len(backend.data) != 0 {
		t.Fatalf("unbounded contention or dropped error: writes=%d err=%v", backend.writes, err)
	}
	loadErr := errors.New("connection closed")
	backend.loadErr = loadErr
	if _, err := store.Record(context.Background(), 42, "session", event, received); !errors.Is(err, loadErr) ||
		backend.writes != maxCASAttempts {
		t.Fatalf("Redis read error was hidden: writes=%d err=%v", backend.writes, err)
	}
	if got := NewRedisStateStore(nil); got != nil {
		t.Fatal("missing Redis should leave persistence unconfigured")
	}
}
