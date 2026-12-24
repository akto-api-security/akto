package intent

import (
	"context"
	"fmt"
	"os"
	"sync"
	"testing"
	"time"

	redis "github.com/redis/go-redis/v9"
)

func TestRecordReplaces(t *testing.T) {
	record := func(accepted bool, createdAt int64) Record {
		return Record{Accepted: accepted, CreatedAt: createdAt}
	}
	for name, tc := range map[string]struct {
		incoming, stored Record
		want             bool
	}{
		"later prompt after the first":        {record(true, 2), record(true, 1), false},
		"first prompt that finished late":     {record(true, 1), record(true, 2), true},
		"blocked after accepted":              {record(false, 2), record(true, 1), false},
		"accepted after blocked":              {record(true, 2), record(false, 1), true},
		"accepted despite a newer blocked":    {record(true, 1), record(false, 2), true},
		"newer blocked":                       {record(false, 2), record(false, 1), true},
		"older blocked that finished late":    {record(false, 1), record(false, 2), false},
		"same accepted prompt processed once": {record(true, 1), record(true, 1), false},
	} {
		t.Run(name, func(t *testing.T) {
			if got := tc.incoming.replaces(tc.stored); got != tc.want {
				t.Fatalf("replaces = %v, want %v", got, tc.want)
			}
		})
	}
}

func TestStoreConcurrentSaves(t *testing.T) {
	url := os.Getenv("REDIS_TEST_URL")
	if url == "" {
		t.Skip("REDIS_TEST_URL is not set")
	}
	opts, err := redis.ParseURL(url)
	if err != nil {
		t.Fatal(err)
	}
	client := redis.NewClient(opts)
	defer client.Close()
	store, ctx := NewStore(client), context.Background()
	key := Key("1", fmt.Sprint(time.Now().UnixNano()))
	defer client.Del(ctx, key)

	if got, err := store.Get(ctx, key); got != nil || err != nil {
		t.Fatalf("missing record: %v, %v", got, err)
	}
	var wg sync.WaitGroup
	for i := range 20 {
		wg.Go(func() {
			if _, err := store.Save(ctx, key, Record{Accepted: i%2 == 0, CreatedAt: int64(i + 1)}); err != nil {
				t.Error(err)
			}
		})
	}
	wg.Wait()
	got, err := store.Get(ctx, key)
	if err != nil || !got.Accepted || got.CreatedAt != 1 {
		t.Fatalf("got %+v, %v; want the earliest accepted record", got, err)
	}
	if ttl := client.TTL(ctx, key).Val(); ttl <= 0 || ttl > recordTTL {
		t.Fatalf("ttl = %v", ttl)
	}
}
