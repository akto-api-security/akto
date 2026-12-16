package validator

import (
	"context"
	"encoding/json"
	"strings"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/guardcache"
	"go.uber.org/zap"
)

// The prompt store keeps the last texts each agent sent or received, in Redis, so a later step can tell apart an
// agent's system prompt, user prompts, ordinary tool output (bash) and external tool output (web search).
// It is on only when PROMPT_STORE_TTL_SEC > 0 and REDIS_URL is set. Text is stored as received, not redacted:
// turn it on only where that data may be kept. Read it with: redis-cli LRANGE 'prompts:<account>:<agent>' 0 -1
const (
	promptKeyPrefix    = "prompts:"
	promptMaxEntries   = 100       // per agent, newest first
	promptMaxBytes     = 32 * 1024 // of each text, from its start
	promptRedisTimeout = 50 * time.Millisecond
)

type promptEntry struct {
	Time    int64  `json:"time"` // unix seconds
	Session string `json:"session,omitempty"`
	Dir     string `json:"dir"`             // "request" or "response"
	Event   string `json:"event,omitempty"` // hook event header, e.g. UserPromptSubmit
	Tool    string `json:"tool,omitempty"`  // hook tool-call toolName
	Path    string `json:"path,omitempty"`
	Text    string `json:"text"`
}

// promptAgentKey is "prompts:{account}:{device}.{agent}" for a coding-agent hook host ("{device}.ai-agent.{agent}",
// or "{device}.{agent}.{mcp-server}" for the agent's MCP calls), else "prompts:{account}:{host}".
// ponytail: an MCP host counts as an agent's only when its middle segment is in skillAgentAliases; other agents'
// MCP calls get a list per MCP host. Add their hook spellings there.
func promptAgentKey(account, host string) string {
	host = canonicalServerToken(strings.TrimSpace(host))
	if parts := strings.SplitN(host, ".", 3); len(parts) == 3 {
		if parts[1] == auditTypeAIAgent {
			host = parts[0] + "." + parts[2]
		} else if _, ok := skillAgentAliases[parts[1]]; ok {
			host = parts[0] + "." + parts[1]
		}
	}
	return promptKeyPrefix + account + ":" + host
}

// hookEvent returns the value of the hook-event header the coding-agent hooks send (x-claude-hook, ...), or "".
func hookEvent(headers map[string]string) string {
	for k, v := range headers {
		if strings.HasSuffix(strings.ToLower(k), "-hook") {
			return v
		}
	}
	return ""
}

// storePrompt appends text to its agent's list in the background; it never delays or fails a verdict.
// requestPayload is the raw request payload, read for the hook tool name.
func (s *Service) storePrompt(valCtx *mcp.ValidationContext, dir, requestPayload, text string) {
	if s.config == nil || s.config.PromptStoreTTLSec <= 0 || text == "" || valCtx.McpServerName == "" {
		return
	}
	client := guardcache.GetRedisClient()
	if client == nil {
		return
	}
	if len(text) > promptMaxBytes {
		text = text[:promptMaxBytes]
	}
	tool, _ := toolCallFromPayload(requestPayload)
	entry, _ := json.Marshal(promptEntry{Time: time.Now().Unix(), Session: valCtx.SessionID, Dir: dir,
		Event: hookEvent(valCtx.RequestHeaders), Tool: tool, Path: valCtx.Endpoint, Text: text})
	key := promptAgentKey(valCtx.AktoAccountID, valCtx.McpServerName)
	ttl := time.Duration(s.config.PromptStoreTTLSec) * time.Second
	go func() {
		ctx, cancel := context.WithTimeout(context.Background(), promptRedisTimeout)
		defer cancel()
		pipe := client.TxPipeline()
		pipe.LPush(ctx, key, entry)
		pipe.LTrim(ctx, key, 0, promptMaxEntries-1)
		pipe.Expire(ctx, key, ttl)
		if _, err := pipe.Exec(ctx); err != nil {
			s.logger.Debug("Prompt store write failed", zap.String("key", key), zap.Error(err))
		}
	}()
}
