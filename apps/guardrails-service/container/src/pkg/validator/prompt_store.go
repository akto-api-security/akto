package validator

import (
	"bytes"
	"context"
	"encoding/json"
	"net"
	"strings"
	"sync"
	"sync/atomic"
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
	promptMaxEntries   = 1000       // per agent, newest first, unless PROMPT_STORE_MAX_ENTRIES says otherwise
	promptMaxBytes     = 128 * 1024 // of each text, from its start
	promptRedisTimeout = 50 * time.Millisecond
	promptQueueSize    = 256      // pending writes; more are dropped
	promptRawBudget    = 64 << 20 // bytes of full request payloads waiting in the queue to be parsed
)

type promptEntry struct {
	Time    int64  `json:"time"` // unix seconds
	Session string `json:"session,omitempty"`
	Dir     string `json:"dir"`             // "request" or "response"
	Event   string `json:"event,omitempty"` // hook event header, e.g. UserPromptSubmit
	Tool    string `json:"tool,omitempty"`  // hook tool-call toolName
	Path    string `json:"path,omitempty"`
	Text    string `json:"text"`
	// System is an LLM request body's top-level "system" (Anthropic) or "instructions" (OpenAI Responses) field,
	// first 128 KB: past 128 KB the text alone can lose it (Anthropic bodies put "messages" first).
	System string `json:"system,omitempty"`
}

type promptWrite struct {
	key   string
	ttl   time.Duration
	keep  int64  // newest entries kept
	raw   string // request payload to read the tool name (and, for a request, the system prompt) from; "" for none
	entry promptEntry
}

// One writer drains promptWrites, so the store holds at most one connection of the Redis pool it shares with the
// verdict cache, and a slow Redis costs dropped entries, never a waiting request.
var (
	promptWrites     = make(chan promptWrite, promptQueueSize)
	promptWriterOnce sync.Once
	promptRawBytes   atomic.Int64 // len of the raw payloads in promptWrites, kept under promptRawBudget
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
// request payload (the text itself, for a request), parsed in the background for the tool name and system prompt.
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
	raw := requestPayload
	if dir != "request" && len(raw) > promptMaxBytes {
		raw = "" // a response needs only the hook tool name, and hook tool calls are small
	}
	if n := int64(len(raw)); promptRawBytes.Add(n) > promptRawBudget { // a burst of large bodies: skip parsing them
		promptRawBytes.Add(-n)
		raw = ""
	}
	keep := int64(s.config.PromptStoreMaxEntries)
	if keep <= 0 { // LTRIM 0 -1 would keep every entry
		keep = promptMaxEntries
	}
	promptWriterOnce.Do(func() { go s.writePrompts(client) })
	w := promptWrite{
		key:  promptAgentKey(valCtx.AktoAccountID, valCtx.McpServerName, valCtx.ContextSource == types.ContextSourceEndpoint),
		ttl:  time.Duration(s.config.PromptStoreTTLSec) * time.Second,
		keep: keep,
		raw:  raw,
		entry: promptEntry{Time: time.Now().Unix(), Session: valCtx.SessionID, Dir: dir,
			Event: hookEvent(valCtx.RequestHeaders), Path: valCtx.Endpoint, Text: capText(text)},
	}
	select {
	case promptWrites <- w:
	default: // queue full (Redis slow or down): drop
		promptRawBytes.Add(-int64(len(raw)))
	}
}

// writePrompts appends each queued entry to its agent's list, trims the list and renews its expiry.
func (s *Service) writePrompts(client *redis.Client) {
	var warned time.Time
	for w := range promptWrites {
		var p struct {
			ToolName     string          `json:"toolName"`
			System       json.RawMessage `json:"system"`
			Instructions json.RawMessage `json:"instructions"`
		}
		if json.Unmarshal([]byte(w.raw), &p) == nil {
			w.entry.Tool = strings.TrimSpace(p.ToolName)
			if w.entry.Dir == "request" {
				w.entry.System = capText(jsonText(p.System) + jsonText(p.Instructions))
			}
		}
		promptRawBytes.Add(-int64(len(w.raw)))
		var buf bytes.Buffer
		enc := json.NewEncoder(&buf)
		enc.SetEscapeHTML(false) // <, >, & as is: stored size stays near the text's own
		_ = enc.Encode(w.entry)
		ctx, cancel := context.WithTimeout(context.Background(), promptRedisTimeout)
		pipe := client.TxPipeline()
		pipe.LPush(ctx, w.key, bytes.TrimSuffix(buf.Bytes(), []byte("\n")))
		pipe.LTrim(ctx, w.key, 0, w.keep-1)
		pipe.Expire(ctx, w.key, w.ttl)
		_, err := pipe.Exec(ctx)
		cancel()
		if err != nil && time.Since(warned) > time.Minute {
			warned = time.Now()
			s.logger.Warn("Prompt store write failed (logged at most once a minute)", zap.String("key", w.key), zap.Error(err))
		}
	}
}

// capText keeps text's first promptMaxBytes, cut on a character boundary, as a copy so the queue doesn't keep the
// whole payload alive.
func capText(text string) string {
	if len(text) <= promptMaxBytes {
		return text
	}
	n := promptMaxBytes
	for n > 0 && !utf8.RuneStart(text[n]) {
		n--
	}
	return strings.Clone(text[:n])
}

// jsonText is a JSON value as text: a string unquoted, anything else (e.g. Anthropic's system blocks) as JSON;
// "" for null or absent.
func jsonText(raw json.RawMessage) string {
	var s string
	if json.Unmarshal(raw, &s) == nil {
		return s
	}
	if len(raw) == 0 || string(raw) == "null" {
		return ""
	}
	return string(raw)
}
