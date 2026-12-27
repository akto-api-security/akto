package dbabstractor

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp/localization"
)

func TestTranslationStore(t *testing.T) {
	t.Setenv("DATABASE_ABSTRACTOR_SERVICE_TOKEN", "test")
	key := localization.Key{AccountID: "1", PolicyID: "abc", Language: "es", MessageHash: "hash"}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			localization.Key
			TranslatedMessage string
		}
		if json.NewDecoder(r.Body).Decode(&body) != nil || body.Key != key || r.Header.Get("Authorization") != "test" || r.Method != "POST" {
			t.Error("invalid request")
		}
		switch r.URL.Path {
		case "/fetchGuardrailTranslation":
			w.Write([]byte(`{"translatedMessage":"bloqueado"}`))
		case "/saveGuardrailTranslation":
			if body.TranslatedMessage != "bloqueado" {
				t.Error("missing translation")
			}
		default:
			t.Error(r.URL.Path)
		}
	}))
	defer srv.Close()
	c := Client{baseURL: srv.URL, httpClient: srv.Client()}
	text, err := c.FetchTranslation(context.Background(), key)
	if err != nil || text != "bloqueado" {
		t.Fatal(text, err)
	}
	if err = c.SaveTranslation(context.Background(), key, text); err != nil {
		t.Fatal(err)
	}
}

func TestTranslationStoreCancelsInFlightRequest(t *testing.T) {
	t.Setenv("DATABASE_ABSTRACTOR_SERVICE_TOKEN", "test")
	key := localization.Key{AccountID: "1", PolicyID: "abc", Language: "es", MessageHash: "hash"}
	for _, tc := range []struct {
		name string
		call func(context.Context, *Client) error
	}{
		{"fetch", func(ctx context.Context, c *Client) error {
			_, err := c.FetchTranslation(ctx, key)
			return err
		}},
		{"save", func(ctx context.Context, c *Client) error {
			return c.SaveTranslation(ctx, key, "bloqueado")
		}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			started := make(chan struct{})
			serverCanceled := make(chan struct{})
			release := make(chan struct{})
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				_, _ = io.Copy(io.Discard, r.Body)
				close(started)
				select {
				case <-r.Context().Done():
					close(serverCanceled)
				case <-release:
				}
			}))
			defer srv.Close()
			defer close(release)

			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()
			client := &Client{baseURL: srv.URL, httpClient: srv.Client()}
			result := make(chan error, 1)
			go func() { result <- tc.call(ctx, client) }()
			select {
			case <-started:
			case <-time.After(2 * time.Second):
				t.Fatal("server did not receive the request")
			}
			cancel()
			select {
			case err := <-result:
				if !errors.Is(err, context.Canceled) {
					t.Fatalf("expected context cancellation, got %v", err)
				}
			case <-time.After(2 * time.Second):
				t.Fatal("client did not return after cancellation")
			}
			select {
			case <-serverCanceled:
			case <-time.After(2 * time.Second):
				t.Fatal("server request context was not canceled")
			}
		})
	}
}
