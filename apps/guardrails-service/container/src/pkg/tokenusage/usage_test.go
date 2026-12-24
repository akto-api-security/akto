package tokenusage

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/utils"
)

func TestParallelAgentGuardCalls(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set(callsHeader, "2")
		w.Header().Set(coveredHeader, "1")
		w.Header().Set(inputHeader, "11")
		w.Header().Set(outputHeader, "3")
		fmt.Fprint(w, `{"is_valid":true,"content":"safe"}`)
	}))
	defer server.Close()
	t.Setenv(utils.ScannerAPIURLEnv, server.URL)
	api, llm := mcp.GetGlobalAPIClient(), mcp.GetGlobalLLMClient()
	a, l := api.Transport, llm.Transport
	defer func() { api.Transport, llm.Transport = a, l }()
	Instrument(server.URL, api, llm)
	ctx, usage := Collect(context.Background())
	headers := http.Header{}
	usage.WriteHeaders(headers)
	if headers.Get(callsHeader) != "0" || headers.Get(coveredHeader) != "0" || headers.Get(inputHeader) != "" {
		t.Fatal("missing usage should be omitted")
	}
	var wg sync.WaitGroup
	wg.Go(func() {
		if _, err := mcp.NewScannerClient().ScanSingle(ctx, "hello", mcp.ScannerInfo{ScannerName: "PromptInjection"}); err != nil {
			t.Error(err)
		}
	})
	wg.Go(func() {
		if _, err := mcp.CallGuardrailsLLM(ctx, "hello"); err != nil {
			t.Error(err)
		}
	})
	wg.Wait()
	usage.WriteHeaders(headers)
	if headers.Get(callsHeader) != "4" || headers.Get(coveredHeader) != "2" || headers.Get(inputHeader) != "22" || headers.Get(outputHeader) != "6" {
		t.Fatalf("unexpected totals: %v", headers)
	}
}

func TestMissingUsageAndLegacyWorker(t *testing.T) {
	_, usage := Collect(context.Background())
	h := http.Header{}
	h.Set(callsHeader, "1")
	h.Set(coveredHeader, "0")
	usage.add(h)
	result := http.Header{}
	usage.WriteHeaders(result)
	if result.Get(callsHeader) != "1" || result.Get(coveredHeader) != "0" || result.Get(inputHeader) != "" {
		t.Fatal(result)
	}
	usage.add(nil)
	result = http.Header{}
	usage.WriteHeaders(result)
	if result.Get(callsHeader) != "" || result.Get(coveredHeader) != "" {
		t.Fatal(result)
	}
}
