package validator

import (
	"context"
	"testing"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/localization"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/pkg/session"
	"go.uber.org/zap"
)

type promptDetector struct{ text string }

func (d *promptDetector) DetectLanguage(text string) (string, bool) { d.text = text; return "", false }

func TestBlockLanguageSource(t *testing.T) {
	mgr, err := session.NewSessionManager("", "", "", "", time.Minute, zap.NewNop())
	if err != nil {
		t.Fatal(err)
	}
	d := &promptDetector{}
	s := Service{sessionMgr: mgr, messages: localization.New(d, nil, nil)}
	policies := []types.Policy{{HexID: "abc", ActualPolicyID: "policy", BlockedMessage: "Blocked"}}
	vc := &mcp.ValidationContext{SessionID: "s", AktoAccountID: "1", RequestHeaders: map[string]string{"Accept-Language": "de"}}
	request := func(payload string) {
		vc.RequestPayload = payload
		mgr.TrackRequest("s", "r", payload)
		s.preparePrompt(vc, payload, true)
	}
	check := func(response, allowed bool, behaviour, want string) {
		t.Helper()
		d.text = ""
		result := &mcp.ValidationResult{Allowed: allowed, Behaviour: behaviour, Metadata: types.ThreatMetadata{PolicyName: "policy", Reason: "PII"}}
		payload := vc.RequestPayload
		if response {
			payload = vc.ResponsePayload
		}
		s.applyBlockedMessage(context.Background(), result, policies, vc, payload, response)
		if d.text != want || result.Metadata.Reason != "PII" {
			t.Fatalf("detected on %q, expected %q", d.text, want)
		}
	}
	request(`{"messages":[{"role":"system","content":"system"},{"role":"user","content":"hola mundo"}]}`)
	check(false, true, "block", "")
	check(false, false, "warn", "")
	check(false, true, "alert", "")
	check(false, false, "block", "hola mundo")
	vc.ResponsePayload = `{"choices":[{"message":{"content":"bonjour"}}]}`
	check(true, false, "block", "bonjour")
	request(`{"jsonrpc":"2.0","method":"tools/call","params":{"name":"delete"}}`)
	check(false, false, "block", "hola mundo")
	request(`{"tool_name":"Bash"}`)
	check(true, false, "block", "hola mundo")
	request(`{"text":"こんにちは"}`)
	vc.Endpoint = "/tool/files"
	request("delete file")
	check(false, false, "block", "こんにちは")
	vc.AktoAccountID = "2"
	request("delete file")
	check(false, false, "block", "")

	// A tool's query can supply the language for either side of this call only.
	vc.SessionID = "fresh"
	vc.Endpoint = "/mcp"
	request(`{"method":"tools/call","params":{"arguments":{"query":"東京の天気を教えてください"}}}`)
	check(false, false, "block", "東京の天気を教えてください")
	s.preparePrompt(vc, vc.RequestPayload, false)
	check(true, false, "block", "東京の天気を教えてください")
	request(`{"method":"tools/call","params":{"arguments":{"id":123}}}`)
	check(false, false, "block", "")
	check(true, false, "block", "")
}
