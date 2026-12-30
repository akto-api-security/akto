package validator

import (
	"context"
	"strings"
	"testing"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/models"
	"github.com/akto-api-security/guardrails-service/pkg/config"
	"go.uber.org/zap"
)

type capturingBatchProcessor struct {
	mcp.RequestProcessor
	request, response *string
}

func (p capturingBatchProcessor) ProcessRequest(_ context.Context, payload string, _ *mcp.ValidationContext, _ []types.Policy, _ map[string]*types.AuditPolicy, _ bool) (*mcp.ProcessResult, error) {
	*p.request = payload
	return &mcp.ProcessResult{ShouldForward: true}, nil
}

func (p capturingBatchProcessor) ProcessResponse(_ context.Context, payload string, _ *mcp.ValidationContext, _ []types.Policy) (*mcp.ProcessResult, error) {
	*p.response = payload
	return &mcp.ProcessResult{ShouldForward: true}, nil
}

func TestBatchValidationHonoursIgnorePhrasesOfApplicablePoliciesOnly(t *testing.T) {
	applies := types.Policy{
		Info: types.PolicyInfo{Name: "applies"}, ApplyToAllServers: true,
		IgnorePhrases: []types.IgnorePhrase{{Phrase: "Acme Insurance"}},
	}
	elsewhere := types.Policy{
		Info: types.PolicyInfo{Name: "elsewhere"}, SelectedMcpServers: map[string]struct{}{"other.example.com": {}},
		IgnorePhrases: []types.IgnorePhrase{{Phrase: "Globex"}},
	}
	policies := []types.Policy{applies, elsewhere}

	var request, response string
	s := &Service{
		config:    &config.Config{},
		logger:    zap.NewNop(),
		skipPaths: &pathSkipper{},
		processor: capturingBatchProcessor{request: &request, response: &response},
		cache: &policyCache{
			lastFetched:                  time.Now(),
			policies:                     policies,
			ignorePhraseMatchersByPolicy: compileIgnorePhraseMatchersByPolicy(policies),
		},
		mcpListCache: &mcpListCache{lastFetched: time.Now()},
	}

	results, err := s.ValidateBatch(context.Background(), []models.IngestDataBatch{{
		Method: "POST", Path: "/chat", RequestHeaders: `{"host":"example.com"}`,
		RequestPayload:  `{"text":"Acme Insurance asked Globex"}`,
		ResponsePayload: `{"text":"Globex replied to Acme Insurance"}`,
	}}, "AGENTIC", true)
	if err != nil || len(results) != 1 {
		t.Fatalf("results=%v err=%v", results, err)
	}

	for side, payload := range map[string]string{"request": request, "response": response} {
		if strings.Contains(payload, "Acme Insurance") || !strings.Contains(payload, "Globex") {
			t.Errorf("%s was checked as %q", side, payload)
		}
	}
	r := results[0]
	if r.RequestModified || r.RequestModifiedPayload != "" || r.ResponseModified || r.ResponseModifiedPayload != "" {
		t.Errorf("an ignored phrase must not count as a modification: %+v", r)
	}
}
