package session

import (
	"net/http"
	"testing"
)

func TestExtractConversationID(t *testing.T) {
	for name, tc := range map[string]struct {
		header map[string]string
		body   string
		want   string
	}{
		"hook session in the body":  {nil, `{"x-akto-installer-akto_session_id":"s1"}`, "s1"},
		"outer header":              {map[string]string{"X-Session-Id": "s2"}, "", "s2"},
		"conversation over session": {map[string]string{"X-Session-Id": "s2", "X-Conversation-Id": "c1"}, "", "c1"},
		"conversation in the body":  {map[string]string{"X-Session-Id": "s2"}, `{"x-conversation-id":"c1"}`, "c1"},
		"user id is not a session":  {map[string]string{"X-User-Id": "u1"}, `{"x-user-id":"u1"}`, ""},
		"invalid body":              {nil, "{", ""},

		"first conversation in shared session": {
			body: `{"x-akto-installer-akto_session_id":"shared","x-akto-installer-akto_conversation_id":"thread-a"}`,
			want: "thread-a",
		},
		"second conversation in shared session": {
			body: `{"x-akto-installer-akto_session_id":"shared","x-akto-installer-akto_conversation_id":"thread-b"}`,
			want: "thread-b",
		},
		"installer conversation over outer session": {
			header: map[string]string{"X-Session-Id": "s2"},
			body:   `{"x-akto-installer-akto_conversation_id":"c2"}`,
			want:   "c2",
		},
		"installer conversation in outer header": {
			header: map[string]string{"x-akto-installer-akto_conversation_id": "c2"},
			want:   "c2",
		},
		"explicit conversation over installer": {
			header: map[string]string{"x-akto-installer-akto_conversation_id": "c2"},
			body:   `{"x-conversation-id":"c1"}`,
			want:   "c1",
		},
		"empty installer conversation": {
			body: `{"x-akto-installer-akto_session_id":"s1","x-akto-installer-akto_conversation_id":""}`,
			want: "s1",
		},
	} {
		t.Run(name, func(t *testing.T) {
			r := &http.Request{Header: http.Header{}}
			for k, v := range tc.header {
				r.Header.Set(k, v)
			}
			if got := ExtractConversationID(r, tc.body); got != tc.want {
				t.Fatalf("got %q, want %q", got, tc.want)
			}
		})
	}
	if got := ExtractSessionID(map[string]string{"x-session-id": "s1", "x-conversation-id": "c1"}); got != "s1" {
		t.Fatalf("session tracking changed: %q", got)
	}
	if got := ExtractSessionID(map[string]string{"x-user-id": "u1"}); got != "u1" {
		t.Fatalf("session fallback changed: %q", got)
	}
}
