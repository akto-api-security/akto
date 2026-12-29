package validator

import (
	"strings"
	"testing"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/models"
	"go.uber.org/zap"
)

func modelTestService(policies ...types.Policy) *Service {
	return &Service{logger: zap.NewNop(), cache: &policyCache{blockedModels: mcp.CompileBlockedModelRules(policies)}}
}

func modelCtx(model string) *mcp.ValidationContext {
	h := map[string]string{}
	if model != "" {
		h["X-Akto-Installer-Model"] = model
	}
	return &mcp.ValidationContext{RequestHeaders: h}
}

func skipThreatParams(payload string) *models.ValidateRequestParams {
	skip := true
	return &models.ValidateRequestParams{RequestPayload: payload, SkipThreat: &skip}
}

func TestRequestModel(t *testing.T) {
	cases := []struct {
		name, header, payload, want string
	}{
		{"header", "claude-opus-5-5", `{"model":"gpt-5.1"}`, "claude-opus-5-5"},
		{"body model", "", `{"model":"us.anthropic.claude-opus-5-5-v1:0","messages":[]}`, "us.anthropic.claude-opus-5-5-v1:0"},
		{"no model", "", `{"prompt":"hi"}`, ""},
		{"non-string model", "", `{"model":{"id":"x"}}`, ""},
		{"not json", "", `model: gpt-5.1`, ""},
		{"empty", "", "", ""},
	}
	for _, c := range cases {
		if got := requestModel(skipThreatParams(c.payload), modelCtx(c.header)); got != c.want {
			t.Errorf("%s: requestModel = %q, want %q", c.name, got, c.want)
		}
	}
}

func TestCheckBlockedModel_BlockList(t *testing.T) {
	p := types.Policy{Info: types.PolicyInfo{Name: "no-opus"}, Behaviour: "block", BlockedModels: []string{"claude-opus-*"}}
	s := modelTestService(p)
	policies := []types.Policy{p}

	res := s.checkBlockedModel(skipThreatParams("{}"), modelCtx("claude-opus-5-5"), "{}", "", "", policies)
	if res == nil || res.Allowed {
		t.Fatalf("claude-opus-5-5 should be blocked, got %+v", res)
	}
	if res.Metadata.RuleViolated != "BlockedModel" || res.Metadata.PolicyName != "no-opus" ||
		!strings.Contains(res.Reason, "claude-opus-5-5") || !strings.Contains(res.Reason, "claude-opus-*") {
		t.Errorf("unexpected block result: %+v", res)
	}
	if res := s.checkBlockedModel(skipThreatParams("{}"), modelCtx("claude-sonnet-5-6"), "{}", "", "", policies); res != nil {
		t.Errorf("claude-sonnet-5-6 should be allowed, got %+v", res)
	}
	// Inference hook: model only in the request body.
	if res := s.checkBlockedModel(skipThreatParams(`{"model":"claude-opus-5-5"}`), modelCtx(""), "{}", "", "", policies); res == nil {
		t.Errorf("model from the request body should be checked")
	}
}

func TestCheckBlockedModel_AllowListAndUnknownModel(t *testing.T) {
	p := types.Policy{Info: types.PolicyInfo{Name: "sonnet-only"}, BlockedModels: []string{"claude-sonnet-*"}, BlockedModelsAllowOnly: true}
	s := modelTestService(p)
	policies := []types.Policy{p}

	res := s.checkBlockedModel(skipThreatParams("{}"), modelCtx("gpt-5.1"), "{}", "", "", policies)
	if res == nil || !strings.Contains(res.Reason, "not in the allowed models") {
		t.Fatalf("gpt-5.1 should be blocked by the allow-list, got %+v", res)
	}
	if res := s.checkBlockedModel(skipThreatParams("{}"), modelCtx("claude-sonnet-5-6"), "{}", "", "", policies); res != nil {
		t.Errorf("allowed model must not be blocked, got %+v", res)
	}
	// First prompt of a new session: no model known yet.
	if res := s.checkBlockedModel(skipThreatParams(`{"prompt":"hi"}`), modelCtx(""), "{}", "", "", policies); res != nil {
		t.Errorf("a request with no model must not be blocked, got %+v", res)
	}
}

func TestCheckBlockedModel_OnlyApplicablePolicies(t *testing.T) {
	p := types.Policy{Info: types.PolicyInfo{Name: "no-opus"}, BlockedModels: []string{"claude-opus-*"}}
	s := modelTestService(p)
	// The policy is not among those that apply to this request (e.g. scoped to another server).
	other := []types.Policy{{Info: types.PolicyInfo{Name: "other"}}}
	if res := s.checkBlockedModel(skipThreatParams("{}"), modelCtx("claude-opus-5-5"), "{}", "", "", other); res != nil {
		t.Errorf("rules of a policy that does not apply must not block, got %+v", res)
	}
}

func TestBlockedModel_AlertPolicyNeverBlocks(t *testing.T) {
	alertPolicy := types.Policy{Info: types.PolicyInfo{Name: "alert"}, Behaviour: "alert", BlockedModels: []string{"claude-opus-*"}}
	s := modelTestService(alertPolicy)
	enforcing, alerting := partitionAlertPolicies([]types.Policy{alertPolicy})

	if res := s.checkBlockedModel(skipThreatParams("{}"), modelCtx("claude-opus-5-5"), "{}", "", "", enforcing); res != nil {
		t.Errorf("an alert policy's model rule must not block, got %+v", res)
	}
	if model, name, _, hit := s.matchBlockedModel(skipThreatParams("{}"), modelCtx("claude-opus-5-5"), alerting); !hit || name != "alert" || model != "claude-opus-5-5" {
		t.Errorf("alert hit must still be found for reporting, got %q %q %v", model, name, hit)
	}
}
