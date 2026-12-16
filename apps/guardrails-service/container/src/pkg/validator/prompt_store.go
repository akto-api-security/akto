package validator

import (
	"bytes"
	"context"
	"encoding/json"
	"net"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/guardcache"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	redis "github.com/redis/go-redis/v9"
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
	promptQueueSize    = 256 // pending writes; more are dropped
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

type promptWrite struct {
	key            string
	ttl            time.Duration
	requestPayload string // read for the hook tool name; "" when longer than promptMaxBytes
	entry          promptEntry
}

// One writer drains promptWrites, so the store holds at most one connection of the Redis pool it shares with the
// verdict cache, and a slow Redis costs dropped entries, never a waiting request.
var (
	promptWrites     = make(chan promptWrite, promptQueueSize)
	promptWriterOnce sync.Once
)

// promptAgentKey is "prompts:{account}:{device}.{agent}" for a coding-agent hook host: "{device}.ai-agent.{agent}",
// or, for endpoint traffic, "{device}.{agent}.{mcp-server}" (the agent's MCP calls). Else "prompts:{account}:{host}".
// ponytail: an MCP host counts as an agent's only when its middle segment is in skillAgentAliases; other agents'
// MCP calls get a list per MCP host. Add their hook spellings there.
func promptAgentKey(account, host string, endpoint bool) string {
	host = strings.TrimSpace(host)
	if h, _, err := net.SplitHostPort(host); err == nil {
		host = h
	}
	host = canonicalServerToken(host)
	if parts := strings.SplitN(host, ".", 3); len(parts) == 3 {
		if parts[1] == auditTypeAIAgent {
			host = parts[0] + "." + parts[2]
		} else if _, ok := skillAgentAliases[parts[1]]; ok && endpoint {
			host = parts[0] + "." + parts[1]
		}
	}
	return promptKeyPrefix + account + ":" + host
}

// hookEvent returns the value of the hook-event header the coding-agent hooks send (x-claude-hook,
// x-cursor-hook, ...), or "".
func hookEvent(headers map[string]string) string {
	for k, v := range headers {
		if strings.HasSuffix(strings.ToLower(k), "-hook") {
			return v
		}
	}
	return ""
}

// storePrompt queues text for its agent's list; it never delays or fails a verdict. requestPayload is the raw
// request payload, read for the hook tool name.
func (s *Service) storePrompt(valCtx *mcp.ValidationContext, dir, requestPayload, text string) {
	if s.config == nil || s.config.PromptStoreTTLSec <= 0 || text == "" || valCtx.McpServerName == "" {
		return
	}
	if s.skipPaths != nil && s.skipPaths.enabled() && s.skipPaths.shouldSkip(valCtx.McpServerName, valCtx.Endpoint) {
		return
	}
	client := guardcache.GetRedisClient()
	if client == nil {
		return
	}
	if len(text) > promptMaxBytes {
		n := promptMaxBytes
		for n > 0 && !utf8.RuneStart(text[n]) { // cut on a character boundary
			n--
		}
		text = strings.Clone(text[:n]) // a copy, so the queue doesn't keep the whole payload alive
	}
	if len(requestPayload) > promptMaxBytes {
		requestPayload = "" // hook tool calls are small; the path still names the tool
	}
	promptWriterOnce.Do(func() { go s.writePrompts(client) })
	w := promptWrite{
		key:            promptAgentKey(valCtx.AktoAccountID, valCtx.McpServerName, valCtx.ContextSource == types.ContextSourceEndpoint),
		ttl:            time.Duration(s.config.PromptStoreTTLSec) * time.Second,
		requestPayload: requestPayload,
		entry: promptEntry{Time: time.Now().Unix(), Session: valCtx.SessionID, Dir: dir,
			Event: hookEvent(valCtx.RequestHeaders), Path: valCtx.Endpoint, Text: text},
	}
	select {
	case promptWrites <- w:
	default: // queue full (Redis slow or down): drop
	}
}

// writePrompts appends each queued entry to its agent's list, trims the list and renews its expiry.
func (s *Service) writePrompts(client *redis.Client) {
	var warned time.Time
	for w := range promptWrites {
		w.entry.Tool, _ = toolCallFromPayload(w.requestPayload)
		var buf bytes.Buffer
		enc := json.NewEncoder(&buf)
		enc.SetEscapeHTML(false) // <, >, & as is: stored size stays near the text's own
		_ = enc.Encode(w.entry)
		ctx, cancel := context.WithTimeout(context.Background(), promptRedisTimeout)
		pipe := client.TxPipeline()
		pipe.LPush(ctx, w.key, bytes.TrimSuffix(buf.Bytes(), []byte("\n")))
		pipe.LTrim(ctx, w.key, 0, promptMaxEntries-1)
		pipe.Expire(ctx, w.key, w.ttl)
		_, err := pipe.Exec(ctx)
		cancel()
		if err != nil && time.Since(warned) > time.Minute {
			warned = time.Now()
			s.logger.Warn("Prompt store write failed (logged at most once a minute)", zap.String("key", w.key), zap.Error(err))
		}
	}
}
