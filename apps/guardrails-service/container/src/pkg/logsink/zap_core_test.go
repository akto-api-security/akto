package logsink

import (
	"strings"
	"testing"
	"time"

	"github.com/akto-api-security/guardrails-service/pkg/slack"
	"go.uber.org/zap/zapcore"
)

func TestFormatDBLogMessagePlain(t *testing.T) {
	ent := zapcore.Entry{
		Time:    time.Date(2026, 5, 26, 9, 7, 28, 416123456, time.UTC),
		Level:   zapcore.InfoLevel,
		Message: "Session manager started",
	}
	fields := map[string]interface{}{
		"cyborgURL":    "https://ultron.akto.io",
		"syncInterval": "5m0s",
	}

	msg := formatDBLogMessage(ent, ent.Message, fields)
	if strings.Contains(msg, "\tINFO\t") || strings.Contains(msg, "guardrails-service") {
		t.Fatalf("log must not include level or logger name prefix, got %q", msg)
	}
	if !strings.HasPrefix(msg, "2026-05-26 09:07:28.416123456 ") {
		t.Fatalf("expected nanosecond timestamp prefix, got %q", msg)
	}
	if !strings.Contains(msg, "Session manager started") {
		t.Fatalf("missing message, got %q", msg)
	}
	if strings.Contains(msg, "map[") {
		t.Fatalf("fields must be key=value, got %q", msg)
	}
	if !strings.Contains(msg, "cyborgURL=https://ultron.akto.io") {
		t.Fatalf("missing structured field, got %q", msg)
	}
}

func TestFormatDBLogMessageTimestampSeconds(t *testing.T) {
	ent := zapcore.Entry{
		Time: time.Date(2026, 5, 26, 6, 31, 2, 500_123_456, time.UTC),
	}
	wholeSeconds := time.Date(2026, 5, 26, 6, 31, 2, 0, time.UTC).Unix()
	if ent.Time.Unix() != wholeSeconds {
		t.Fatalf("timestamp field must be whole seconds, got %d want %d", ent.Time.Unix(), wholeSeconds)
	}
	if ent.Time.Format(logTimeLayout) != "2026-05-26 06:31:02.500123456" {
		t.Fatalf("log text must include nanoseconds, got %s", ent.Time.Format(logTimeLayout))
	}
}

func TestSplitPayloadFields(t *testing.T) {
	fields := map[string]interface{}{
		"requestID":             "request-1",
		"payloadBytes":          200,
		"allowed":               false,
		"payloadBare":           "request content",
		"payloadToValidate":     "response content",
		"fullProcessResultJSON": "nested validation output",
		"blockedResponse":       map[string]string{"reason": "user content"},
		"raw_response":          "scanner response content",
		"error_body":            "scanner response error",
		"originalPayload":       "original prompt content",
		"cleanedPayload":        "normalized prompt content",
		"message":               "ordinary diagnostic text",
		"response":              "ordinary response status",
	}
	metadata, payload := splitPayloadFields("Validation result", fields)
	for _, key := range []string{"requestID", "payloadBytes", "allowed", "message", "response"} {
		if _, ok := metadata[key]; !ok {
			t.Errorf("missing metadata field %q", key)
		}
	}
	for _, key := range []string{"payloadBare", "payloadToValidate", "fullProcessResultJSON", "blockedResponse", "raw_response", "error_body", "originalPayload", "cleanedPayload"} {
		if _, ok := payload[key]; !ok {
			t.Errorf("missing payload field %q", key)
		}
		if _, ok := metadata[key]; ok {
			t.Errorf("payload field %q leaked into metadata", key)
		}
	}
}

func TestSplitPayloadFieldsSlackAlert(t *testing.T) {
	fields := map[string]interface{}{"message": "A prompt included user@example.com"}
	metadata, payload := splitPayloadFields(slack.MissingWebhookLogMessage, fields)
	if payload["message"] != fields["message"] {
		t.Fatal("Slack alert message must be redacted")
	}
	if _, ok := metadata["message"]; ok {
		t.Fatal("Slack alert message leaked into metadata")
	}
}

func TestSplitPayloadFieldsAgentGuardResponse(t *testing.T) {
	fields := map[string]interface{}{"response": "Found a phone number", "elapsed": "12ms"}
	metadata, payload := splitPayloadFields("[LLMClient] guardrails: agent-guard response received", fields)
	if payload["response"] != fields["response"] || metadata["elapsed"] != fields["elapsed"] {
		t.Fatal("Agent-guard response must be redacted with its elapsed time preserved")
	}
	if _, ok := metadata["response"]; ok {
		t.Fatal("Agent-guard response leaked into metadata")
	}
}
