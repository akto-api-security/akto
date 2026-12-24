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

	StatusAccepted = "accepted"
	// StatusUnverified went through without a completed check; its task must not authorize actions.
	StatusUnverified = "unverified"
	StatusRejected   = "rejected"
)

type Record struct {
	ConversationID    string `json:"conversationId"`
	UserID            string `json:"userId"`
	AgentID           string `json:"agentId"`
	InjectionDetected string `json:"injectionDetected"`
	InjectionCategory string `json:"injectionCategory"`
	Decision          string `json:"decision"`
	Status            string `json:"status"`
	// A rejected prompt carries no Task.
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
	// Truncated means the prompt or its lists were cut, so constraints may be missing.
	Truncated bool `json:"truncated"`
}

func HashPrompt(conversationID, prompt string) string {
	sum := sha256.Sum256([]byte(conversationID + "\x00" + prompt))
	return hex.EncodeToString(sum[:])
}

// Settled means the prompt reached the agent, so later prompts are not the first one.
func (r Record) Settled() bool {
	return r.Status == StatusAccepted || r.Status == StatusUnverified
}

// replaces keeps the earliest settled prompt, or the latest one until a prompt settles.
func (r Record) replaces(stored Record) bool {
	if r.Settled() && stored.Settled() {
		return r.CreatedAt < stored.CreatedAt
	}
	if r.Settled() || stored.Settled() {
		return r.Settled()
	}
	return r.CreatedAt >= stored.CreatedAt
}
