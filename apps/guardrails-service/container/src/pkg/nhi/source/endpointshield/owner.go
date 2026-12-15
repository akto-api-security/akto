package endpointshield

import (
	"strings"

	"github.com/akto-api-security/akto-endpoint-shield/agentparser"

	"github.com/akto-api-security/guardrails-service/pkg/dbabstractor"
)

// Owner pairing: an agent's credentials and its login usually live in different files (Claude Code:
// Keychain or ~/.claude/.credentials.json vs ~/.claude.json). Both are uploaded by the same OS user's
// agent, so the login found for (device, home, agent) owns that agent's identities there.

const keychainPathPrefix = "keychain:"

// isKeychainListing reports a match from a listing rule ("keychain:<service>/<account>"): it names
// an item without its value, so it arrives with no content.
func isKeychainListing(path string) bool {
	service, ok := strings.CutPrefix(path, keychainPathPrefix)
	return ok && strings.Contains(service, "/")
}

func loginKey(deviceID, home, agent string) string { return deviceID + "|" + home + "|" + agent }

func (s *Source) setLogin(deviceID, home, agent, email string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.logins[loginKey(deviceID, home, agent)] = email
}

func (s *Source) login(deviceID, home, agent string) string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.logins[loginKey(deviceID, home, agent)]
}

// MCP server pairing: the servers in an agent's MCP config on a device and home, for the agent's
// ServerLinker to link credentials whose store does not record their server (agents.LinkServers).

func (s *Source) setServers(deviceID, home, agent string, servers []agentparser.MCPServer) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.servers[loginKey(deviceID, home, agent)] = servers
}

func (s *Source) agentServers(deviceID, home, agent string) []agentparser.MCPServer {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.servers[loginKey(deviceID, home, agent)]
}

// loginsFirst orders a page so agent login files and MCP configs are parsed before the credentials
// they own or name.
func (s *Source) loginsFirst(results []dbabstractor.FileInspectionResult) []dbabstractor.FileInspectionResult {
	var logins, configs, rest []dbabstractor.FileInspectionResult
	for _, r := range results {
		switch {
		case isLogin(r):
			logins = append(logins, r)
		case hasRole(r, agentparser.RoleMCPConfig):
			configs = append(configs, r)
		default:
			rest = append(rest, r)
		}
	}
	return append(append(logins, configs...), rest...)
}

// isLogin reports whether an agent result is the agent's login file (all matches of a rule share its role).
func isLogin(r dbabstractor.FileInspectionResult) bool { return hasRole(r, agentparser.RoleLogin) }

func hasRole(r dbabstractor.FileInspectionResult, role agentparser.Role) bool {
	return r.Agent != "" && len(r.Matches) > 0 && strings.EqualFold(r.Matches[0].Role, string(role))
}

// homeOf is the home of the OS user whose agent produced the result: reported by the shield, or
// (older shields) derived from a "~/..." target's expanded path.
func homeOf(r dbabstractor.FileInspectionResult, t Target, m dbabstractor.FileInspectionMatch) string {
	if r.UserHome != "" {
		return r.UserHome
	}
	if rel, ok := strings.CutPrefix(t.Path, "~"); ok && strings.HasSuffix(m.Path, rel) {
		return strings.TrimSuffix(m.Path, rel)
	}
	return ""
}

// osUserOf is the OS account of a home folder: /Users/mann, /home/mann or C:\Users\mann -> mann.
func osUserOf(home string) string {
	home = strings.TrimRight(strings.ReplaceAll(home, "\\", "/"), "/")
	return home[strings.LastIndex(home, "/")+1:]
}
