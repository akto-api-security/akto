package drift

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"strconv"
	"strings"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
)

func newJudgeModel(scannerURL string) func(context.Context, int, string) (string, error) {
	// Share agent-guard's transport while keeping request and reply content
	// out of the generic LLM client's payload and error logging.
	client := *mcp.GetGlobalLLMClient()
	client.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	endpoint := strings.TrimRight(scannerURL, "/") + "/guardrails/llm"
	return func(ctx context.Context, account int, prompt string) (string, error) {
		body, err := json.Marshal(map[string]string{"prompt": prompt, "account_id": strconv.Itoa(account)})
		if err != nil {
			return "", err
		}
		req, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, bytes.NewReader(body))
		if err != nil {
			return "", err
		}
		req.Header.Set("Content-Type", "application/json")
		resp, err := client.Do(req)
		if err != nil {
			return "", err
		}
		defer resp.Body.Close()
		if resp.StatusCode != http.StatusOK {
			return "", errors.New("agent-guard judge request failed")
		}
		const maxJudgeResponseBytes = 1024
		reply, err := io.ReadAll(io.LimitReader(resp.Body, maxJudgeResponseBytes+1))
		if err != nil {
			return "", err
		}
		var result struct {
			Content string `json:"content"`
		}
		if len(reply) > maxJudgeResponseBytes || json.Unmarshal(reply, &result) != nil {
			return "", errors.New("invalid agent-guard judge response")
		}
		return result.Content, nil
	}
}
