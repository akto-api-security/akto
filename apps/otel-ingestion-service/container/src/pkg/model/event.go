package model

import "time"

type OtelIngestEvent struct {
	AccountID     int
	Source        string
	SignalType    string
	EventName     string
	Timestamp     time.Time
	Attributes    map[string]string
	CorrelationID string
	// Calls holds the model API calls of a merged prompt turn, one per api_request.
	Calls []LlmCall
}

// LlmCall is one model API call, in the "calls" shape mini-runtime's LlmUsage reads
// (it totals the tokens, keeps the per-call list and uses CostUsd as the call's cost).
type LlmCall struct {
	CallID           string   `json:"callId"`
	Model            string   `json:"model"`
	Speed            string   `json:"speed,omitempty"`
	InputTokens      int      `json:"inputTokens"`
	CacheReadTokens  int      `json:"cacheReadTokens"`
	CacheWriteTokens int      `json:"cacheWriteTokens"`
	OutputTokens     int      `json:"outputTokens"`
	CostUsd          *float64 `json:"costUsd,omitempty"`
}
