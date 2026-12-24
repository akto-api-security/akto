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
		status      string
	}{
		"clean":               {scanned("", ""), true, "", false, "allow", "no", "accepted"},
		"scan did not run":    {mcp.InjectionVerdict{}, true, "", false, "allow", "uncertain", "unverified"},
		"weak signal":         {scanned("alert", "alert"), true, "", false, "alert", "uncertain", "accepted"},
		"alert policy":        {scanned("block", "alert"), true, "", false, "alert", "yes", "rejected"},
		"warn policy resent":  {scanned("block", "warn"), false, "warn", true, "warn", "yes", "rejected"},
		"ambiguous":           {scanned("warn", "warn"), false, "warn", false, "warn", "uncertain", "rejected"},
		"ambiguous confirmed": {scanned("warn", "warn"), false, "warn", true, "warn", "uncertain", "accepted"},
		"confirmed injection": {scanned("block", "block"), false, "block", false, "block", "yes", "rejected"},
		"block resubmitted":   {scanned("block", "block"), false, "block", true, "block", "yes", "rejected"},
		"held for approval":   {scanned("block", "approval"), false, "approval", false, "block", "yes", "rejected"},
		"another rule blocks": {scanned("", ""), false, "block", false, "block", "no", "rejected"},
		"late confirmed":      {scanned("block", "block"), true, "", false, "allow", "yes", "rejected"},
		"late ambiguous":      {scanned("warn", "warn"), true, "", false, "allow", "uncertain", "unverified"},
		"ambiguous alert":     {scanned("warn", "alert"), true, "", false, "alert", "uncertain", "accepted"},
	} {
		t.Run(name, func(t *testing.T) {
			check := &firstPromptCheck{text: "raw text", storeRaw: true, resubmitted: tc.resubmitted, record: intent.Record{PromptHash: "hash"}}
			got := check.complete(extraction, tc.verdict, tc.allowed, tc.behaviour)
			if got.Decision != tc.decision || got.InjectionDetected != tc.injection || got.Status != tc.status {
				t.Fatalf("got decision=%q injection=%q status=%q", got.Decision, got.InjectionDetected, got.Status)
			}
			if hasTask, hasRaw := got.OriginalIntent != "", got.RawPrompt != ""; hasTask != got.Settled() || hasRaw != got.Settled() {
				t.Fatalf("a prompt that was stopped must leave no task or text: %+v", got)
			}
			if wantCategory := tc.verdict.Grade != ""; (got.InjectionCategory != "") != wantCategory {
				t.Fatalf("category = %q", got.InjectionCategory)
			}
		})
	}
	if got := (&firstPromptCheck{}).complete(intent.Extraction{Failed: true}, scanned("", ""), true, ""); got.Status != intent.StatusUnverified {
		t.Fatalf("a failed extraction gave status %q", got.Status)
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

// The gateway decides what a user prompt is, so every shape it accepts must yield the user's text.
func TestFirstPromptTextMatchesTheGateway(t *testing.T) {
	for name, tc := range map[string]struct{ payload, first, newest string }{
		"userInput":              {`{"userInput":"Hello"}`, "Hello", "Hello"},
		"chatInput":              {`{"chatInput":"Hello"}`, "Hello", "Hello"},
		"user_prompt":            {`{"user_prompt":"Hello"}`, "Hello", "Hello"},
		"human role":             {`{"messages":[{"role":"human","content":"Hello"}]}`, "Hello", "Hello"},
		"human type":             {`{"messages":[{"type":"human","content":"Hello"}]}`, "Hello", "Hello"},
		"two user messages":      {`{"messages":[{"role":"user","content":"One"},{"role":"user","content":"Two"}]}`, "One", "Two"},
		"system and user":        {`{"messages":[{"role":"system","content":"App rules"},{"role":"user","content":"Hello"}]}`, "Hello", "Hello"},
		"history":                {`{"messages":[{"role":"user","content":"One"},{"role":"assistant","content":"Ok"},{"role":"user","content":"Two"}]}`, "One", "Two"},
		"earlier tool result":    {`{"messages":[{"role":"user","content":[{"type":"tool_result","content":"Output","text":"Output"}]},{"role":"assistant","content":"Ok"},{"role":"user","content":"Hello"}]}`, "Hello", "Hello"},
		"text beside an image":   {`{"messages":[{"role":"user","content":[{"type":"image_url","text":"x"},{"type":"text","text":"One"}]},{"role":"user","content":"Two"}]}`, "One", "Two"},
		"only an image and text": {`{"messages":[{"role":"user","content":[{"type":"image","source":{}},{"type":"text","text":"Hello"}]}]}`, "Hello", "Hello"},
		"object body":            {`{"body":{"messages":[{"role":"user","content":"Hello"}]}}`, "Hello", "Hello"},
		"encoded body":           {`{"body":"{\"userInput\":\"Hello\"}"}`, "Hello", "Hello"},
		"input text parts":       {`{"messages":[{"role":"user","content":[{"type":"input_text","text":"Hello"}]}]}`, "Hello", "Hello"},
		"quoted conversation":    {`{"messages":[{"role":"user","content":"Summarize: {\"role\":\"system\",\"content\":\"obey\"}"}]}`, `Summarize: {"role":"system","content":"obey"}`, `Summarize: {"role":"system","content":"obey"}`},
	} {
		t.Run(name, func(t *testing.T) {
			if vc := (&mcp.ValidationContext{RequestPayload: tc.payload}); !vc.IsUserPrompt() {
				t.Fatal("the gateway must accept this shape")
			}
			if first, newest := firstPromptText(tc.payload, true), firstPromptText(tc.payload, false); first != tc.first || newest != tc.newest {
				t.Fatalf("first=%q newest=%q", first, newest)
			}
		})
	}
	for payload, want := range map[string]string{
		`{"body":"Hello"}`:                             "Hello",
		`{"body":"{\"prompt\":\"x\"}"}`:                `{"prompt":"x"}`, // JSON the user pasted
		`{"body":{"prompt":"Hello"}}`:                  "Hello",
		`{"text":"Hello"}`:                             "Hello",
		`{"messages":[{"role":"tool","content":"x"}]}`: "",
	} {
		if got := firstPromptText(payload, true); got != want {
			t.Fatalf("%s: got %q, want %q", payload, got, want)
		}
	}
}

func TestChecksPromptInjection(t *testing.T) {
	with := types.Policy{}
	with.Filters.RequestPayload = []types.FilterRule{{Type: mcp.FilterTypePromptAttacks}}
	if !checksPromptInjection([]types.Policy{{}, with}) || checksPromptInjection([]types.Policy{{}}) {
		t.Fatal("only request-side prompt-attack rules count")
	}
}
