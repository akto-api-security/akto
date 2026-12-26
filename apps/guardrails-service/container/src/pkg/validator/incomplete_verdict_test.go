package validator

import (
	"context"
	"testing"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/models"
	"github.com/akto-api-security/guardrails-service/pkg/config"
	"go.uber.org/zap"
)

type uncheckedAllowProcessor struct {
	mcp.RequestProcessor
}

func (uncheckedAllowProcessor) ProcessRequestParallel(context.Context, string, *mcp.ValidationContext, []types.Policy, map[string]*types.AuditPolicy, bool) (*mcp.ProcessResult, error) {
	return &mcp.ProcessResult{ShouldForward: true, Incomplete: true}, nil
}

func (uncheckedAllowProcessor) ProcessResponseParallel(context.Context, string, *mcp.ValidationContext, []types.Policy) (*mcp.ProcessResult, error) {
	return &mcp.ProcessResult{ShouldForward: true, Incomplete: true}, nil
}

// data-ingestion-service marks traffic whose check did not run, so both sides must say so.
func TestAnAllowWithoutEveryCheckSaysSoOnBothSides(t *testing.T) {
	const payload = `{"text":"hello there"}`
	s := &Service{
		config:    &config.Config{},
		logger:    zap.NewNop(),
		skipPaths: &pathSkipper{},
		processor: uncheckedAllowProcessor{},
		cache: &policyCache{
			policies: []types.Policy{{
				Info: types.PolicyInfo{Name: "p"}, ActualPolicyID: "p", HexID: "abc",
				Behaviour: "block", ApplyToAllServers: true,
			}},
		},
		mcpListCache: &mcpListCache{},
	}
	s.cache.lastFetched = time.Now()
	s.mcpListCache.lastFetched = time.Now()
	skipThreat := true
	params := &models.ValidateRequestParams{
		Method: "POST", Path: "/chat", RequestPayload: payload, RequestHeaders: `{"host":"example.com"}`,
		AktoAccountID: "1", ContextSource: "ENDPOINT", PolicyName: "p", SkipThreat: &skipThreat,
	}

	request, _, err := s.ValidateRequest(context.Background(), params, "", "")
	if err != nil || request == nil || !request.Allowed || !request.Incomplete {
		t.Fatalf("request: %+v, err=%v, want an incomplete allow", request, err)
	}
	response, _, err := s.ValidateResponse(context.Background(), params, payload, "", "")
	if err != nil || response == nil || !response.Allowed || !response.Incomplete {
		t.Fatalf("response: %+v, err=%v, want an incomplete allow", response, err)
	}
}
