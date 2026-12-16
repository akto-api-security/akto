package validator

import (
	"strings"
	"testing"
)

func TestPromptAgentKey(t *testing.T) {
	for _, c := range []struct {
		host     string
		endpoint bool
		want     string
	}{
		{"Bob-Laptop.ai-agent.claudecli", true, "prompts:1000:bob-laptop.claudecli"},               // hook prompt / tool call
		{"bob-laptop.ai-agent.claude-agent-sdk", true, "prompts:1000:bob-laptop.claude-agent-sdk"}, // names kept as sent
		{"bob-laptop.claudecli.github-mcp", true, "prompts:1000:bob-laptop.claudecli"},             // MCP call: under its agent
		{"bob-laptop.cursor.linear.app", true, "prompts:1000:bob-laptop.cursor"},
		{"api.claude.ai", false, "prompts:1000:api.claude.ai"}, // gateway traffic: its own host, not device "api"
		{"api.openai.com:443", false, "prompts:1000:api.openai.com"},
		{"localhost:4000", false, "prompts:1000:localhost"},
	} {
		if got := promptAgentKey("1000", c.host, c.endpoint); got != c.want {
			t.Errorf("promptAgentKey(%q, endpoint=%v) = %q, want %q", c.host, c.endpoint, got, c.want)
		}
	}
}

func TestPromptSystemText(t *testing.T) {
	if got := jsonText([]byte(`"You are Claude Code."`)); got != "You are Claude Code." {
		t.Errorf("string system: %q", got)
	}
	if got := jsonText([]byte(`[{"type":"text","text":"hi"}]`)); got != `[{"type":"text","text":"hi"}]` {
		t.Errorf("block system: %q", got)
	}
	if jsonText(nil) != "" || jsonText([]byte(`null`)) != "" {
		t.Error("absent or null system should be empty")
	}
	long := strings.Repeat("a", promptMaxBytes-1) + "é" // the cut falls inside "é"
	if got := capText(long); len(got) != promptMaxBytes-1 {
		t.Errorf("capText kept %d bytes, want %d (cut before the split character)", len(got), promptMaxBytes-1)
	}
}
