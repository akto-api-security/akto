package dbabstractor

import (
	"io"
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestFetchLogRedactionSetting(t *testing.T) {
	for _, tc := range []struct {
		body    string
		enabled bool
	}{
		{`{"accountSettings":{"redactGuardrailsLogPayloads":true}}`, true},
		{`{"accountSettings":{"redactGuardrailsLogPayloads":false}}`, false},
		{`{"accountSettings":{}}`, true},
		{`{"accountSettings":null}`, true},
		{`{}`, true},
	} {
		server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.Method != http.MethodGet || r.URL.Path != "/api/fetchAccountSettings" || r.Header.Get("Content-Type") != "" {
				w.WriteHeader(http.StatusBadRequest)
				return
			}
			_, _ = io.WriteString(w, tc.body)
		}))
		t.Setenv("DATABASE_ABSTRACTOR_SERVICE_URL", server.URL)
		t.Setenv("DATABASE_ABSTRACTOR_SERVICE_TOKEN", "test-token")
		enabled, err := NewLogClient().RedactGuardrailsLogPayloads()
		server.Close()
		if err != nil || enabled != tc.enabled {
			t.Fatalf("settings %s: got %v, %v, want %v", tc.body, enabled, err, tc.enabled)
		}
	}
}
