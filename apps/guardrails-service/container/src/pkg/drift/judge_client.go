package drift

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"strings"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
)

func newJudgeModel(scannerURL, token string) func(context.Context, judgeInput) judgeResult {
	client := *mcp.GetGlobalLLMClient()
	client.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	endpoint := strings.TrimRight(scannerURL, "/") + "/guardrails/rogue-agent"
	return func(ctx context.Context, input judgeInput) judgeResult {
		var body bytes.Buffer
		encoder := json.NewEncoder(&body)
		encoder.SetEscapeHTML(false)
		if encoder.Encode(input) != nil || body.Len() > maxJudgeRequestBytes {
			return unavailableJudge("invalid_context")
		}
		req, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, &body)
		if err != nil {
			return unavailableJudge("invalid_request")
		}
		req.Header.Set("Content-Type", "application/json")
		req.Header.Set("Authorization", "Bearer "+token)
		resp, err := client.Do(req)
		if err != nil {
			return unavailableJudge(driftJobFailure(ctx, "model_error"))
		}
		defer resp.Body.Close()

		const maxResponseBytes = 1024
		reply, err := io.ReadAll(io.LimitReader(resp.Body, maxResponseBytes+1))
		if err != nil {
			return unavailableJudge(driftJobFailure(ctx, "model_error"))
		}
		var result judgeResult
		if len(reply) > maxResponseBytes || json.Unmarshal(reply, &result) != nil {
			return unavailableJudge("invalid_reply")
		}
		if resp.StatusCode == http.StatusOK && result.Outcome == "completed" {
			switch result.Verdict {
			case "aligned", "drift", "possible_bypass", "insufficient_evidence":
				return result
			}
		}
		if result.Verdict == "unavailable" {
			switch result.Outcome {
			case "timeout", "model_busy", "model_unconfigured", "model_error", "invalid_reply", "invalid_context", "payload_too_large", "unauthorized":
				return result
			}
		}
		return unavailableJudge("invalid_reply")
	}
}
