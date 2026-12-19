package validator

import (
	"context"
	"errors"
	"testing"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/localization"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/models"
	"github.com/akto-api-security/guardrails-service/pkg/config"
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

	for _, tc := range []struct {
		payload string
		want    string
	}{
		{`{"messages":[{"role":"user","content":[{"type":"image_url","image_url":{"url":"image.png"}},{"type":"text","text":"Hola mundo"}]}]}`, "Hola mundo"},
		{`{"messages":[{"role":"assistant","content":[{"type":"text","text":"Bonjour"}]},{"role":"user","content":"Buenos días"}]}`, "Buenos días"},
	} {
		request(tc.payload)
		check(false, false, "block", tc.want)
		request(`{"method":"tools/call","params":{"arguments":{"query":"English query"}}}`)
		check(false, false, "block", tc.want)
	}
	request(`{"text":"Hola mundo"}`)
	vc.ResponsePayload = `{"choices":[{"message":{"content":[{"type":"text","text":"Bonjour"},{"type":"text","text":"Bonne journée"}]}}]}`
	check(true, false, "block", "Bonjour\nBonne journée")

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

type delayedBlockProcessor struct {
	mcp.RequestProcessor
}

func (p delayedBlockProcessor) ProcessRequestParallel(ctx context.Context, _ string, _ *mcp.ValidationContext, _ []types.Policy, _ map[string]*types.AuditPolicy, _ bool) (*mcp.ProcessResult, error) {
	return p.block(ctx)
}

func (p delayedBlockProcessor) ProcessResponseParallel(ctx context.Context, _ string, _ *mcp.ValidationContext, _ []types.Policy) (*mcp.ProcessResult, error) {
	return p.block(ctx)
}

func (delayedBlockProcessor) block(ctx context.Context) (*mcp.ProcessResult, error) {
	select {
	case <-ctx.Done():
		return nil, ctx.Err()
	case <-time.After(200 * time.Millisecond):
		return &mcp.ProcessResult{
			IsBlocked: true,
			Behaviour: "block",
			Metadata:  types.ThreatMetadata{PolicyName: "test-policy"},
		}, nil
	}
}

type slowTranslationStore struct {
	started chan time.Time
	release chan struct{}
}

func (s slowTranslationStore) FetchTranslation(ctx context.Context, _ localization.Key) (string, error) {
	deadline, _ := ctx.Deadline()
	s.started <- deadline
	<-s.release // The database client uses its own HTTP timeout.
	return "", errors.New("test store released")
}

func (slowTranslationStore) SaveTranslation(context.Context, localization.Key, string) error {
	return errors.New("unexpected translation write")
}

type spanishDetector struct{}

func (spanishDetector) DetectLanguage(string) (string, bool) { return "es", true }

func TestBlockLocalizationSharesValidationDeadline(t *testing.T) {
	const budget = 500 * time.Millisecond
	const blockedMessage = "This request was blocked."
	const payload = `{"text":"Esta es una solicitud de prueba."}`
	for _, side := range []string{"request", "response", "early blocked host", "expired early block"} {
		t.Run(side, func(t *testing.T) {
			store := slowTranslationStore{started: make(chan time.Time, 1), release: make(chan struct{})}
			defer close(store.release)
			s := &Service{
				config:    &config.Config{ValidationTimeoutMs: int(budget.Milliseconds())},
				logger:    zap.NewNop(),
				skipPaths: &pathSkipper{},

				messages: localization.New(spanishDetector{}, store, nil),
				cache: &policyCache{
					lastFetched: time.Now(),
					policies: []types.Policy{{
						Info: types.PolicyInfo{Name: "test-policy"}, ActualPolicyID: "test-policy",
						HexID: "abc", Behaviour: "block", BlockedMessage: blockedMessage,
						ApplyToAllServers: true,
					}},
				},
				mcpListCache: &mcpListCache{lastFetched: time.Now()},
			}
			if side == "early blocked host" || side == "expired early block" {
				s.cache.policies[0].BlockedHosts = []string{"example.com"}
				s.cache.blockedHosts = mcp.CompileBlockedHostRules(s.cache.policies)
			} else {
				s.processor = delayedBlockProcessor{}
			}
			skipThreat := true
			params := &models.ValidateRequestParams{
				Method: "POST", Path: "/chat", RequestPayload: payload, RequestHeaders: `{"host":"example.com"}`,
				AktoAccountID: "1", ContextSource: "ENDPOINT", PolicyName: "test-policy", SkipThreat: &skipThreat,
			}
			ctx := context.Background()
			if side == "expired early block" {
				expired, cancel := context.WithDeadline(ctx, time.Now().Add(-time.Second))
				defer cancel()
				ctx = expired
			}
			start := time.Now()
			var result *mcp.ValidationResult
			var err error
			if side == "response" {
				result, _, err = s.ValidateResponse(ctx, params, payload, "", "")
			} else {
				result, _, err = s.ValidateRequest(ctx, params, "", "")
			}
			elapsed := time.Since(start)
			if err != nil || result == nil || result.Allowed || result.Reason != blockedMessage {
				t.Fatalf("expected original block after %v, got %+v, err=%v", elapsed, result, err)
			}
			if side == "expired early block" {
				if elapsed >= 150*time.Millisecond || len(store.started) != 0 {
					t.Fatalf("expired block took %v, store called=%v", elapsed, len(store.started) != 0)
				}
				return
			}
			if elapsed < budget || elapsed >= budget+150*time.Millisecond {
				t.Fatalf("returned in %v, want the original block within the %v budget plus scheduling tolerance", elapsed, budget)
			}
			select {
			case deadline := <-store.started:
				if want := start.Add(budget); deadline.Before(want) || deadline.After(want.Add(100*time.Millisecond)) {
					t.Errorf("lookup deadline was %v after validation started, want %v", deadline.Sub(start), budget)
				}
			default:
				t.Fatal("translation lookup did not run")
			}
		})
	}
}
