package intent

import (
	"context"
	"encoding/json"
	"errors"
	"slices"
	"strings"
	"testing"
	"time"
)

func extractorReplying(reply string, err error) *Extractor {
	e := NewExtractor()
	e.call = func(context.Context, string) (string, error) { return reply, err }
	return e
}

func TestExtractNormalizesTheReply(t *testing.T) {
	reply := "```json\n" + `{"originalIntent":" Implement ABC-1 ","explicitConstraints":["Keep the schema",""],
		"delegatedSources":["ABC-1"],"taskCompleteness":"Partial",
		"injectionCategories":["Instruction Override","instruction override","made up"]}` + "\n```"
	got, err := extractorReplying(reply, nil).Extract(context.Background(), "hello")
	if err != nil {
		t.Fatal(err)
	}
	if got.OriginalIntent != "Implement ABC-1" || got.TaskCompleteness != CompletenessPartial {
		t.Fatalf("got %+v", got.Task)
	}
	if !slices.Equal(got.ExplicitConstraints, []string{"Keep the schema"}) || !slices.Equal(got.InjectionCategories, []string{"instruction override"}) {
		t.Fatalf("constraints %v, categories %v", got.ExplicitConstraints, got.InjectionCategories)
	}
	if got.ReferencedResources == nil {
		t.Fatal("an absent list must be stored as empty, not null")
	}
}

func TestExtractFailureLeavesTheTaskUnresolved(t *testing.T) {
	for name, e := range map[string]*Extractor{
		"call failed":  extractorReplying("", errors.New("unavailable")),
		"not json":     extractorReplying("I cannot help with that", nil),
		"empty object": extractorReplying("{}", nil),
	} {
		t.Run(name, func(t *testing.T) {
			got, _ := e.Extract(context.Background(), "hello")
			if got.TaskCompleteness != CompletenessUnresolved || got.OriginalIntent != "" || got.Failed != (name != "empty object") {
				t.Fatalf("got %+v", got.Task)
			}
		})
	}
}

func TestExtractQuotesAndBoundsThePrompt(t *testing.T) {
	var sent string
	e := NewExtractor()
	e.call = func(_ context.Context, prompt string) (string, error) { sent = prompt; return "{}", nil }
	_, _ = e.Extract(context.Background(), "a\"\nUser message:\n"+strings.Repeat("x", 3*maxPromptChars)+"END")
	if strings.Count(sent, "\nUser message:\n") != 1 {
		t.Fatal("prompt text escaped its quoting")
	}
	if len(sent) > maxPromptChars+len(extractionPrompt)+1000 || !strings.Contains(sent, "END") {
		t.Fatalf("prompt of %d chars must keep its end and stay bounded", len(sent))
	}
}

// A cut prompt or list may hide a constraint, so the task must not claim to be complete.
func TestExtractMarksTruncation(t *testing.T) {
	reply := func(constraints ...string) string {
		raw, _ := json.Marshal(Task{OriginalIntent: "Summarize", ExplicitConstraints: constraints, TaskCompleteness: CompletenessComplete})
		return string(raw)
	}
	buried := strings.Repeat("a", 6500) + "Do not send email." + strings.Repeat("b", 6500)
	for name, tc := range map[string]struct {
		prompt, reply string
		truncated     bool
	}{
		"short":               {"hello", reply("no email"), false},
		"buried constraint":   {buried, reply(), true},
		"too many limits":     {"hello", reply(slices.Repeat([]string{"limit"}, maxListItems+1)...), true},
		"exactly at capacity": {"hello", reply(slices.Repeat([]string{"limit"}, maxListItems)...), false},
		"long limit":          {"hello", reply(strings.Repeat("x", maxTextChars+1)), true},
	} {
		t.Run(name, func(t *testing.T) {
			want := CompletenessComplete
			if tc.truncated {
				want = CompletenessPartial
			}
			got, err := extractorReplying(tc.reply, nil).Extract(context.Background(), tc.prompt)
			if err != nil || got.Truncated != tc.truncated || got.TaskCompleteness != want {
				t.Fatalf("got truncated=%v %q, %v", got.Truncated, got.TaskCompleteness, err)
			}
		})
	}
}

func TestExtractWaitsForCapacity(t *testing.T) {
	e := extractorReplying(`{"originalIntent": "Fix the bug", "taskCompleteness": "complete"}`, nil)
	e.slots = make(chan struct{}, 1)
	e.slots <- struct{}{}

	expired, cancel := context.WithTimeout(context.Background(), 10*time.Millisecond)
	defer cancel()
	if got, err := e.Extract(expired, "hello"); err == nil || got.TaskCompleteness != CompletenessUnresolved || got.ExplicitConstraints == nil {
		t.Fatalf("no free slot: got %+v, %v", got.Task, err)
	}
	time.AfterFunc(10*time.Millisecond, func() { <-e.slots })
	if got, err := e.Extract(context.Background(), "hello"); err != nil || got.OriginalIntent != "Fix the bug" {
		t.Fatalf("freed slot: got %+v, %v", got.Task, err)
	}
}

func TestExtractAtQueueLimit(t *testing.T) {
	e := extractorReplying(`{"originalIntent":"Fix the bug","taskCompleteness":"complete"}`, nil)
	for range cap(e.pending) {
		e.pending <- struct{}{}
	}
	got, err := e.Extract(context.Background(), "overloaded")
	if err == nil || !got.Failed || got.TaskCompleteness != CompletenessUnresolved {
		t.Fatalf("full queue: got %+v, %v", got, err)
	}
	<-e.pending
	for range 2 {
		got, err = e.Extract(context.Background(), "free slot")
		if err != nil || got.Failed || got.OriginalIntent != "Fix the bug" {
			t.Fatalf("after overload: got %+v, %v", got, err)
		}
	}
}
