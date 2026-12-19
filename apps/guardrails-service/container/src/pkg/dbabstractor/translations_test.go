package dbabstractor

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"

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
