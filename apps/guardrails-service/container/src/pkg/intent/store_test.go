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

func testRedis(t *testing.T) *redis.Client {
	t.Helper()
	url := os.Getenv("REDIS_TEST_URL")
	if url == "" {
		t.Skip("REDIS_TEST_URL is not set")
	}
	opts, err := redis.ParseURL(url)
	if err != nil {
		t.Fatal(err)
	}
	opts.Protocol = 2
	opts.ContextTimeoutEnabled = true
	client := redis.NewClient(opts)
	t.Cleanup(func() { client.Close() })
	return client
}

func TestStoreReplacement(t *testing.T) {
	client := testRedis(t)
	store, ctx := NewStore(client), context.Background()
	record := func(status string, createdAt int64) Record {
		return Record{Status: status, CreatedAt: createdAt}
	}
	for name, tc := range map[string]struct {
		incoming, stored Record
		want             bool
	}{
		"later prompt after the first":        {record(StatusAccepted, 2), record(StatusAccepted, 1), false},
		"first prompt that finished late":     {record(StatusAccepted, 1), record(StatusAccepted, 2), true},
		"blocked after accepted":              {record(StatusRejected, 2), record(StatusAccepted, 1), false},
		"accepted after blocked":              {record(StatusAccepted, 2), record(StatusRejected, 1), true},
		"accepted despite a newer blocked":    {record(StatusAccepted, 1), record(StatusRejected, 2), true},
		"newer blocked":                       {record(StatusRejected, 2), record(StatusRejected, 1), true},
		"older blocked that finished late":    {record(StatusRejected, 1), record(StatusRejected, 2), false},
		"unverified first prompt stays":       {record(StatusAccepted, 2), record(StatusUnverified, 1), false},
		"unverified after blocked":            {record(StatusUnverified, 2), record(StatusRejected, 1), true},
		"rejection after unverified":          {record(StatusRejected, 3), record(StatusUnverified, 2), false},
		"earlier unverified after accepted":   {record(StatusUnverified, 1), record(StatusAccepted, 2), true},
		"equal time rejections":               {record(StatusRejected, 3), record(StatusRejected, 3), true},
		"same accepted prompt processed once": {record(StatusAccepted, 1), record(StatusAccepted, 1), false},
	} {
		t.Run(name, func(t *testing.T) {
			key := Key("1", fmt.Sprint(time.Now().UnixNano()))
			defer client.Del(ctx, key)
			if saved, err := store.Save(ctx, key, tc.stored); !saved || err != nil {
				t.Fatalf("initial save = %v, %v", saved, err)
			}
			saved, err := store.Save(ctx, key, tc.incoming)
			if err != nil || saved != tc.want {
				t.Fatalf("replacement = %v, %v, want %v", saved, err, tc.want)
			}
			want := tc.stored
			if tc.want {
				want = tc.incoming
			}
			got, err := store.Get(ctx, key)
			if err != nil || got == nil || got.CreatedAt != want.CreatedAt || got.Status != want.Status {
				t.Fatalf("stored = %+v, %v, want %+v", got, err, want)
			}
		})
	}
}

func TestStoreConcurrentSaves(t *testing.T) {
	client := testRedis(t)
	for i := range 10 {
		t.Run(fmt.Sprint(i), func(t *testing.T) { testConcurrentSaves(t, client) })
	}
}

func testConcurrentSaves(t *testing.T, client *redis.Client) {
	store, ctx := NewStore(client), context.Background()
	key := Key("1", fmt.Sprint(time.Now().UnixNano()))
	defer client.Del(ctx, key)

	if got, err := store.Get(ctx, key); got != nil || err != nil {
		t.Fatalf("missing record: %v, %v", got, err)
	}
	var wg sync.WaitGroup
	for i := range 20 {
		wg.Go(func() {
			status := StatusAccepted
			if i%2 == 1 {
				status = StatusRejected
			}
			if _, err := store.Save(ctx, key, Record{Status: status, CreatedAt: int64(i + 1)}); err != nil {
				t.Error(err)
			}
		})
	}
	wg.Wait()
	got, err := store.Get(ctx, key)
	if err != nil || got == nil || got.Status != StatusAccepted || got.CreatedAt != 1 {
		t.Fatalf("got %+v, %v; want the earliest accepted record", got, err)
	}
	if ttl := client.TTL(ctx, key).Val(); ttl <= 0 || ttl > recordTTL {
		t.Fatalf("ttl = %v", ttl)
	}
}
