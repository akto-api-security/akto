package validator

import "testing"

func TestPromptAgentKey(t *testing.T) {
	for host, want := range map[string]string{
		"Bob-Laptop.ai-agent.claudecli":        "prompts:1000:bob-laptop.claudecli",        // hook prompt / tool call
		"bob-laptop.ai-agent.claude-agent-sdk": "prompts:1000:bob-laptop.claude-agent-sdk", // agent names kept as sent
		"bob-laptop.claudecli.github-mcp":      "prompts:1000:bob-laptop.claudecli",        // MCP call: under its agent
		"bob-laptop.cursor.linear.app":         "prompts:1000:bob-laptop.cursor",
		"api.openai.com":                       "prompts:1000:api.openai.com", // gateway / proxy traffic: its host
		"litellm":                              "prompts:1000:litellm",
	} {
		if got := promptAgentKey("1000", host); got != want {
			t.Errorf("promptAgentKey(%q) = %q, want %q", host, got, want)
		}
	}
}
