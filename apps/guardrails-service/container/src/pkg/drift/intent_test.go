package drift

import (
	"context"
	"errors"
	"strings"
	"testing"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"go.uber.org/zap"
)

const validIntent = `{"goal":"Find open tickets","systems_in_scope":["jira"],"ops_requested":["read"],"constraints":[]}`

func TestStrictIntentRedactorRejectsAnonymizerPassThrough(t *testing.T) {
	for _, details := range []map[string]any{
		{"error": "anonymizer_unconfigured"},
		{"error": "fetch_failed", "entities_found": []any{}},
		{},
	} {
		redact := strictIntentRedactor(
			func(context.Context, string, mcp.ScannerInfo) (*mcp.ScanResult, error) {
				return &mcp.ScanResult{SanitizedText: "private input", Details: details}, nil
			},
			func(context.Context, string) mcp.DisplayRedaction {
				t.Fatal("unconfirmed scanner response reached the display scrub")
				return mcp.DisplayRedaction{}
			},
		)
		if result := redact(context.Background(), "private input"); !result.Basic || result.Text != "" {
			t.Fatal("anonymizer pass-through was accepted")
		}
	}

	redact := strictIntentRedactor(
		func(context.Context, string, mcp.ScannerInfo) (*mcp.ScanResult, error) {
			return &mcp.ScanResult{SanitizedText: "[MASKED]", Details: map[string]any{"entities_found": []any{}}}, nil
		},
		func(_ context.Context, text string) mcp.DisplayRedaction {
			if text != "[MASKED]" {
				t.Fatal("raw text reached the display scrub")
			}
			return mcp.DisplayRedaction{Text: text}
		},
	)
	if result := redact(context.Background(), "private input"); result.Basic || result.Text != "[MASKED]" {
		t.Fatal("confirmed anonymization was discarded")
	}
}

func TestDecodeIntentCard(t *testing.T) {
	if got, err := decodeIntentCard(validIntent); err != nil || string(got) != validIntent {
		t.Fatalf("valid intent: %s, %v", got, err)
	}
	oversized := `{"goal":"` + strings.Repeat("a", 240) + `","systems_in_scope":["` +
		strings.Repeat("b", 80) + `"],"ops_requested":["read"],"constraints":["` +
		strings.Repeat("c", 80) + `","` + strings.Repeat("d", 80) + `","` + strings.Repeat("e", 80) + `"]}`
	for name, bad := range map[string]string{
		"wrong type":   strings.Replace(validIntent, `["jira"]`, `"jira"`, 1),
		"absent array": strings.Replace(validIntent, `,"constraints":[]`, "", 1),
		"extra field":  strings.TrimSuffix(validIntent, "}") + `,"approved":true}`,
		"extra object": validIntent + "{}",
		"unknown op":   strings.Replace(validIntent, "read", "all", 1),
		"cap":          oversized,
	} {
		t.Run(name, func(t *testing.T) {
			if _, err := decodeIntentCard(bad); !errors.Is(err, errInvalidIntentCard) {
				t.Fatalf("expected invalid intent, got %v", err)
			}
		})
	}
}

type intentCardsStub struct {
	allowed   bool
	published []byte
}

func (s *intentCardsStub) admit(context.Context, int) (bool, error) {
	return s.allowed, nil
}

func (s *intentCardsStub) save(_ context.Context, _ int, _ string, _ TraceEvent, card []byte) (string, error) {
	s.published = card
	return "stored", nil
}

func TestIntentRedactionBeforeModelAndStorage(t *testing.T) {
	store := &intentCardsStub{allowed: true}
	gen := &IntentGenerator{
		cards: store,
		redact: func(_ context.Context, text string) mcp.DisplayRedaction {
			return mcp.DisplayRedaction{Text: strings.ReplaceAll(text, "private-value", "[MASKED]")}
		},
		model: func(_ context.Context, prompt string) (string, error) {
			if strings.Contains(prompt, "private-value") || !strings.Contains(prompt, "[MASKED]") {
				t.Fatalf("unmasked prompt reached model")
			}
			return strings.Replace(validIntent, "Find open tickets", "Find open tickets for private-value", 1), nil
		},
	}
	outcome := gen.generate(context.Background(), 42, "s", TraceEvent{Prompt: "Find tickets for private-value"})
	if outcome != "stored" || strings.Contains(string(store.published), "private-value") ||
		!strings.Contains(string(store.published), "[MASKED]") {
		t.Fatalf("unexpected card publication: %s", outcome)
	}
}

func TestIntentModelReceivesClippedInputMarker(t *testing.T) {
	store := &intentCardsStub{allowed: true}
	gen := &IntentGenerator{
		cards: store,
		redact: func(_ context.Context, text string) mcp.DisplayRedaction {
			return mcp.DisplayRedaction{Text: text}
		},
		model: func(_ context.Context, prompt string) (string, error) {
			if !strings.Contains(prompt, "The prompt has been clipped.") {
				t.Fatal("model was not told its source prompt is incomplete")
			}
			return validIntent, nil
		},
	}
	if got := gen.generate(context.Background(), 42, "s", TraceEvent{Prompt: "Fetch my Jira tickets", PromptTruncated: true}); got != "stored" {
		t.Fatal(got)
	}
}

func TestIntentSkipsUnavailableOrInvalidInput(t *testing.T) {
	for _, tc := range []struct {
		name       string
		rateOK     bool
		basicOn    int
		reply      string
		want       string
		modelCalls int
	}{
		{"rate exhausted", false, 0, validIntent, "rate_limited", 0},
		{"prompt redactor degraded", true, 1, validIntent, "prompt_redaction_unavailable", 0},
		{"output redactor degraded", true, 2, validIntent, "card_redaction_unavailable", 1},
		{"invalid model reply", true, 0, "bad reply", "invalid_card", 1},
	} {
		t.Run(tc.name, func(t *testing.T) {
			store := &intentCardsStub{allowed: tc.rateOK}
			redactions, calls := 0, 0
			gen := &IntentGenerator{
				cards: store,
				redact: func(_ context.Context, text string) mcp.DisplayRedaction {
					redactions++
					return mcp.DisplayRedaction{Text: text, Basic: tc.basicOn == redactions}
				},
				model: func(context.Context, string) (string, error) {
					calls++
					return tc.reply, nil
				},
			}
			got := gen.generate(context.Background(), 42, "s", TraceEvent{Prompt: "Fetch my tickets"})
			if got != tc.want || calls != tc.modelCalls || store.published != nil {
				t.Fatalf("outcome=%q model calls=%d stored=%t", got, calls, store.published != nil)
			}
		})
	}
}

func TestIntentSubmissionShedsWhenBusy(t *testing.T) {
	entered, release := make(chan struct{}), make(chan struct{})
	t.Cleanup(func() { close(release) })
	gen := &IntentGenerator{
		cards: &intentCardsStub{allowed: true}, slots: make(chan struct{}, 1), logger: zap.NewNop(),
		redact: func(_ context.Context, text string) mcp.DisplayRedaction { return mcp.DisplayRedaction{Text: text} },
		model: func(ctx context.Context, _ string) (string, error) {
			close(entered)
			select {
			case <-ctx.Done():
				return "", ctx.Err()
			case <-release:
				return validIntent, nil
			}
		},
	}
	event := TraceEvent{Kind: PromptSubmitted, PromptID: "p", Source: "codex_cli", Prompt: "Fetch Jira tickets", EventTimeMS: 1}
	if got := gen.Submit(42, "s", event); got != "queued" {
		t.Fatal(got)
	}
	select {
	case <-entered:
	case <-time.After(time.Second):
		t.Fatal("background model did not start")
	}
	event.PromptID = "p2"
	if got := gen.Submit(42, "s", event); got != "busy" {
		t.Fatal(got)
	}
}
