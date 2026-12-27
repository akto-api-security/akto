package skipreport

import (
	"context"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/akto-endpoint-shield/utils"
	"github.com/akto-api-security/guardrails-service/pkg/threatapi"
	"go.uber.org/zap"
)

type fakeSender struct {
	batches [][]threatapi.SkippedCheck
	err     error
}

func (f *fakeSender) RecordSkippedChecks(_ context.Context, _ string, checks []threatapi.SkippedCheck) error {
	if f.err != nil {
		return f.err
	}
	f.batches = append(f.batches, checks)
	return nil
}

func (f *fakeSender) last() []threatapi.SkippedCheck { return f.batches[len(f.batches)-1] }

// A fixed clock, ten minutes into an hour.
var startOfTest = time.Unix(1_800_000_000-1_800_000_000%3600+600, 0)

func newTestReporter() (*Reporter, *fakeSender, *time.Time) {
	sender := &fakeSender{}
	clock := startOfTest
	r := New(sender, zap.NewNop(), "42")
	r.now = func() time.Time { return clock }
	return r, sender, &clock
}

var skip = mcp.SkippedCheck{ContextSource: "ENDPOINT", Policy: "p", Rule: "PII-ssn", Reason: mcp.SkipModelError}

func TestFlushSendsRunningTotalsAndAnEmptyListWhenIdle(t *testing.T) {
	r, sender, _ := newTestReporter()
	ctx := context.Background()

	r.flush(ctx)
	if len(sender.batches) != 1 || sender.last() == nil || len(sender.last()) != 0 {
		t.Fatalf("idle flush sent %v, want one empty list", sender.batches)
	}

	r.Record(skip)
	r.Record(skip)
	r.flush(ctx)
	r.Record(skip)
	r.flush(ctx)

	want := threatapi.SkippedCheck{
		HourStart: startOfTest.Unix() - 600, ContextSource: "ENDPOINT", Policy: "p",
		Rule: "PII-ssn", Reason: mcp.SkipModelError, Count: 3,
	}
	if got := sender.last(); len(got) != 1 || got[0] != want {
		t.Fatalf("sent %+v, want %+v", got, want)
	}
}

func TestNoProductIsFiledAsAgentic(t *testing.T) {
	r, sender, _ := newTestReporter()
	r.Record(mcp.SkippedCheck{Policy: "p"})
	r.flush(context.Background())
	if got := sender.last()[0].ContextSource; got != "AGENTIC" {
		t.Fatalf("contextSource = %q, want AGENTIC", got)
	}
}

func TestAFinishedHourIsDroppedOnlyAfterItIsSent(t *testing.T) {
	r, sender, clock := newTestReporter()
	ctx := context.Background()
	r.Record(skip)

	*clock = clock.Add(time.Hour)
	sender.err = errors.New("backend down")
	r.flush(ctx)
	if len(r.rows) != 1 {
		t.Fatal("an unsent row was dropped")
	}

	sender.err = nil
	r.flush(ctx)
	if len(sender.last()) != 1 || len(r.rows) != 0 {
		t.Fatalf("sent %d rows and kept %d, want 1 sent and none kept", len(sender.last()), len(r.rows))
	}
}

func TestUnsentCountsExpire(t *testing.T) {
	r, sender, clock := newTestReporter()
	ctx := context.Background()
	sender.err = errors.New("backend down")
	r.Record(skip)

	*clock = clock.Add(keepFor)
	r.flush(ctx)
	if len(r.rows) != 1 {
		t.Fatal("a row younger than keepFor was dropped")
	}

	*clock = clock.Add(time.Hour)
	r.flush(ctx)
	if len(r.rows) != 0 {
		t.Fatalf("kept %d rows past keepFor", len(r.rows))
	}
}

func TestRowsAreCappedAndSentInBatches(t *testing.T) {
	r, sender, _ := newTestReporter()
	for i := 0; i < maxRows+5; i++ {
		r.Record(mcp.SkippedCheck{Policy: strconv.Itoa(i)})
	}
	// A row already held still counts when the table is full.
	r.Record(mcp.SkippedCheck{Policy: "0"})
	if len(r.rows) != maxRows || r.overflow != 5 {
		t.Fatalf("rows=%d overflow=%d, want %d and 5", len(r.rows), r.overflow, maxRows)
	}

	r.flush(context.Background())
	if len(sender.batches) != maxRows/maxBatch {
		t.Fatalf("batches = %d, want %d", len(sender.batches), maxRows/maxBatch)
	}
	var total uint32
	for _, batch := range sender.batches {
		if len(batch) > maxBatch {
			t.Fatalf("batch of %d is over the limit", len(batch))
		}
		for _, check := range batch {
			total += check.Count
		}
	}
	if total != maxRows+1 {
		t.Fatalf("total = %d, want %d", total, maxRows+1)
	}
}

// The validator, the recorder and the reporter together, with a scanner that is down.
func TestAFailedScanReachesTheSender(t *testing.T) {
	scanner := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusBadGateway)
	}))
	defer scanner.Close()
	t.Setenv(utils.ScannerAPIURLEnv, scanner.URL)
	t.Setenv(enabledEnv, "true")

	r, sender, _ := newTestReporter()
	mcp.SetSkipRecorder(r.Record)
	defer mcp.SetSkipRecorder(nil)

	mcp.NewPolicyValidator().ValidateRequest(context.Background(), `{"prompt":"hello there"}`, &mcp.ValidationContext{
		ContextSource: types.ContextSourceAgentic,
		Policies: []types.Policy{{
			ID: "1", ActualPolicyID: "Prompt attacks", Behaviour: "block",
			Filters: types.PolicyFilters{RequestPayload: []types.FilterRule{{Type: mcp.FilterTypePromptAttacks}}},
		}},
	})
	r.flush(context.Background())

	got := sender.last()
	if len(got) != 1 || got[0].Policy != "Prompt attacks" || got[0].Reason != mcp.SkipScannerError || got[0].Count != 1 {
		t.Fatalf("sent %+v", got)
	}
}

// The JSON must stay what the backend's RecordSkippedChecksRequest reads.
func TestWhatIsPostedToTheBackend(t *testing.T) {
	var path, auth, body string
	status := http.StatusAccepted
	backend := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, req *http.Request) {
		raw, _ := io.ReadAll(req.Body)
		path, auth, body = req.URL.Path, req.Header.Get("Authorization"), string(raw)
		w.WriteHeader(status)
	}))
	defer backend.Close()
	t.Setenv("THREAT_DETECTION_API_URL", backend.URL+"/api/threat_detection/record_malicious_event")
	t.Setenv("AKTO_API_TOKEN", "tok")

	checks := []threatapi.SkippedCheck{{HourStart: 3600, ContextSource: "AGENTIC", Policy: "p", Rule: "r", Reason: "deadline", Count: 2}}
	if err := threatapi.NewClient().RecordSkippedChecks(context.Background(), "pod-1", checks); err != nil {
		t.Fatal(err)
	}
	want := `{"instanceId":"pod-1","checks":[{"hourStart":3600,"contextSource":"AGENTIC","policy":"p","rule":"r","reason":"deadline","count":2}]}`
	if path != "/api/threat_detection/record_skipped_checks" || auth != "Bearer tok" || body != want {
		t.Fatalf("path=%q auth=%q body=%s", path, auth, body)
	}

	status = http.StatusNotFound
	var statusErr *threatapi.StatusError
	err := threatapi.NewClient().RecordSkippedChecks(context.Background(), "pod-1", nil)
	if !errors.As(err, &statusErr) || statusErr.Status != http.StatusNotFound {
		t.Fatalf("err = %v, want a 404 StatusError", err)
	}
}
