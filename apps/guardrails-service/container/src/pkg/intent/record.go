// Package intent stores what the user asked for in a conversation's first prompt.
package intent

import (
	"crypto/sha256"
	"encoding/hex"
)

const (
	CompletenessComplete   = "complete"
	CompletenessPartial    = "partial"
	CompletenessUnresolved = "unresolved"

	InjectionYes       = "yes"
	InjectionNo        = "no"
	InjectionUncertain = "uncertain"

	DecisionAllow = "allow"
	DecisionAlert = "alert"
	DecisionWarn  = "warn"
	DecisionBlock = "block"
)

type Record struct {
	ConversationID    string `json:"conversationId"`
	UserID            string `json:"userId"`
	AgentID           string `json:"agentId"`
	InjectionDetected string `json:"injectionDetected"`
	InjectionCategory string `json:"injectionCategory"`
	Decision          string `json:"decision"`
	// Only an accepted prompt carries a Task.
	Accepted bool `json:"accepted"`
	Task
	RawPrompt string `json:"rawPrompt,omitempty"`
	// PromptHash recognises a warned prompt when the user resubmits it.
	PromptHash string `json:"promptHash,omitempty"`
	CreatedAt  int64  `json:"createdAt"`
}

type Task struct {
	OriginalIntent      string   `json:"originalIntent"`
	ExplicitConstraints []string `json:"explicitConstraints"`
	ReferencedResources []string `json:"referencedResources"`
	DelegatedSources    []string `json:"delegatedSources"`
	DelegationPurpose   string   `json:"delegationPurpose"`
	TaskCompleteness    string   `json:"taskCompleteness"`
}

func HashPrompt(conversationID, prompt string) string {
	sum := sha256.Sum256([]byte(conversationID + "\x00" + prompt))
	return hex.EncodeToString(sum[:])
}

// replaces keeps the earliest accepted prompt, or the latest one until a prompt is accepted.
func (r Record) replaces(stored Record) bool {
	if r.Accepted && stored.Accepted {
		return r.CreatedAt < stored.CreatedAt
	}
	if r.Accepted || stored.Accepted {
		return r.Accepted
	}
	return r.CreatedAt >= stored.CreatedAt
}
