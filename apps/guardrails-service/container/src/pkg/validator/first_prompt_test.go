package validator

import (
	"strings"
	"testing"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/pkg/intent"
)

func TestFirstPromptRecordFollowsTheDecision(t *testing.T) {
	extraction := intent.Extraction{
		Task:                intent.Task{OriginalIntent: "Summarize the email", TaskCompleteness: intent.CompletenessComplete},
		InjectionCategories: []string{"instruction override", "output manipulation"},
	}
	scanned := func(grade, behaviour mcp.Behaviour) mcp.InjectionVerdict {
		return mcp.InjectionVerdict{Scanned: true, Grade: grade, Behaviour: behaviour}
	}
	for name, tc := range map[string]struct {
		verdict     mcp.InjectionVerdict
		allowed     bool
		behaviour   mcp.Behaviour
		resubmitted bool
		decision    string
		injection   string
		accepted    bool
	}{
		"clean":               {scanned("", ""), true, "", false, "allow", "no", true},
		"scan did not run":    {mcp.InjectionVerdict{}, true, "", false, "allow", "uncertain", true},
		"weak signal":         {scanned("alert", "alert"), true, "", false, "alert", "uncertain", true},
		"alert policy":        {scanned("block", "alert"), true, "", false, "alert", "yes", false},
		"warn policy resent":  {scanned("block", "warn"), false, "warn", true, "warn", "yes", false},
		"ambiguous":           {scanned("warn", "warn"), false, "warn", false, "warn", "uncertain", false},
		"ambiguous confirmed": {scanned("warn", "warn"), false, "warn", true, "warn", "uncertain", true},
		"confirmed injection": {scanned("block", "block"), false, "block", false, "block", "yes", false},
		"block resubmitted":   {scanned("block", "block"), false, "block", true, "block", "yes", false},
		"held for approval":   {scanned("block", "approval"), false, "approval", false, "block", "yes", false},
		"another rule blocks": {scanned("", ""), false, "block", false, "block", "no", false},
	} {
		t.Run(name, func(t *testing.T) {
			check := &firstPromptCheck{text: "raw text", storeRaw: true, resubmitted: tc.resubmitted, record: intent.Record{PromptHash: "hash"}}
			got := check.complete(extraction, tc.verdict, tc.allowed, tc.behaviour)
			if got.Decision != tc.decision || got.InjectionDetected != tc.injection || got.Accepted != tc.accepted {
				t.Fatalf("got decision=%q injection=%q accepted=%v", got.Decision, got.InjectionDetected, got.Accepted)
			}
			if hasTask, hasRaw := got.OriginalIntent != "", got.RawPrompt != ""; hasTask != tc.accepted || hasRaw != tc.accepted {
				t.Fatalf("a prompt that was stopped must leave no task or text: %+v", got)
			}
			if wantCategory := tc.verdict.Grade != ""; (got.InjectionCategory != "") != wantCategory {
				t.Fatalf("category = %q", got.InjectionCategory)
			}
		})
	}
	check := &firstPromptCheck{text: "raw text"}
	if got := check.complete(extraction, scanned("", ""), true, ""); got.RawPrompt != "" {
		t.Fatal("the raw prompt must not be stored by default")
	}
	check = &firstPromptCheck{text: strings.Repeat("a", 1<<20), storeRaw: true}
	if got := check.complete(extraction, scanned("", ""), true, ""); got.RawPrompt == "" || len(got.RawPrompt) > 1<<14 {
		t.Fatalf("a long raw prompt must be bounded, got %d bytes", len(got.RawPrompt))
	}
}

func TestChecksPromptInjection(t *testing.T) {
	with := types.Policy{}
	with.Filters.RequestPayload = []types.FilterRule{{Type: mcp.FilterTypePromptAttacks}}
	if !checksPromptInjection([]types.Policy{{}, with}) || checksPromptInjection([]types.Policy{{}}) {
		t.Fatal("only request-side prompt-attack rules count")
	}
}
