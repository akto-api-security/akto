package drift

import (
	"context"
	"strings"
	"testing"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
)

func TestStrictTaskRedactorRejectsAnonymizerPassThrough(t *testing.T) {
	for _, details := range []map[string]any{
		{"error": "anonymizer_unconfigured"},
		{"error": "fetch_failed", "entities_found": []any{}},
		{},
	} {
		redact := strictTaskRedactor(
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

	redact := strictTaskRedactor(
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

type taskStoreStub struct {
	task      string
	truncated bool
}

func (s *taskStoreStub) admitTask(context.Context, int) (bool, error)  { return true, nil }
func (s *taskStoreStub) admitReply(context.Context, int) (bool, error) { return true, nil }
func (s *taskStoreStub) save(_ context.Context, _ int, _ string, _ TraceEvent, task string, truncated bool) (string, error) {
	s.task, s.truncated = task, truncated
	return "stored", nil
}

func TestCapturePublishesRedactedReplyWithinReplyBudget(t *testing.T) {
	store := &taskStoreStub{}
	text := strings.Repeat("x", maxReplyBytes-1) + "é"
	capture := TaskCapture{store: store, redact: func(_ context.Context, raw string) mcp.DisplayRedaction {
		if raw != "private reply" {
			t.Fatalf("redaction received %q", raw)
		}
		return mcp.DisplayRedaction{Text: text}
	}}
	event := TraceEvent{Kind: TraceStopped, Reply: "private reply", Prompt: "unused"}
	if status := capture.capture(context.Background(), 42, "s", event); status != "stored" ||
		len(store.task) != maxReplyBytes-1 || !store.truncated {
		t.Fatalf("unexpected reply result: %s len=%d truncated=%t", status, len(store.task), store.truncated)
	}
}
func TestCapturePersistsOnlyBoundedRedactedTask(t *testing.T) {
	store := &taskStoreStub{}
	task := strings.Repeat("x", maxAnchorBytes-1) + "é"
	capture := TaskCapture{store: store, redact: func(context.Context, string) mcp.DisplayRedaction {
		return mcp.DisplayRedaction{Text: task}
	}}
	if status := capture.capture(context.Background(), 42, "s", TraceEvent{Prompt: "private task"}); status != "stored" ||
		store.task != task[:maxAnchorBytes-1] || !store.truncated {
		t.Fatalf("unexpected stored task, status=%s len=%d clipped=%t", status, len(store.task), store.truncated)
	}
	store.task = ""
	capture.redact = func(context.Context, string) mcp.DisplayRedaction {
		return mcp.DisplayRedaction{Text: "private task", Basic: true}
	}
	if status := capture.capture(context.Background(), 42, "s", TraceEvent{Prompt: "private task"}); status != "task_redaction_unavailable" || store.task != "" {
		t.Fatalf("unconfirmed task was published: %s", status)
	}
}

func TestTaskEnvelopeRequiresCompletenessMetadata(t *testing.T) {
	for _, raw := range []string{`{"task":"Fetch Jira tickets"}`, `{"task":"","task_truncated":false}`, `{"goal":"old intent card"}`} {
		if _, _, err := decodeStoredTask(raw); err == nil {
			t.Errorf("accepted invalid task envelope %s", raw)
		}
	}
	if text, clipped, err := decodeStoredTask(`{"task":"Fetch Jira tickets","task_truncated":true}`); err != nil || text != "Fetch Jira tickets" || !clipped {
		t.Fatalf("got %q, %t, %v", text, clipped, err)
	}
}
