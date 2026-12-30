package validator

import (
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"regexp"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/guardcache"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/localization"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/models"
	"github.com/akto-api-security/guardrails-service/pkg/auth"
	"github.com/akto-api-security/guardrails-service/pkg/config"
	"github.com/akto-api-security/guardrails-service/pkg/dbabstractor"
	"github.com/akto-api-security/guardrails-service/pkg/intent"
	"github.com/akto-api-security/guardrails-service/pkg/session"
	"github.com/akto-api-security/guardrails-service/pkg/threatapi"
	"github.com/google/uuid"
	"go.uber.org/zap"
	"golang.org/x/sync/errgroup"
	"golang.org/x/sync/singleflight"
)

// policyRefreshResult bundles refreshed policy cache fields for singleflight callers.
type policyRefreshResult struct {
	policies      []types.Policy
	auditPolicies map[string]*types.AuditPolicy
	compiledRules map[string]*regexp.Regexp
	hasAuditRules bool
}

// policyCache holds cached policies and their metadata
// anomalyCfg is a cached per-policy anomaly configuration used at validate time.
type anomalyCfg struct {
	ToolCallLimit int
	ErrorLimit    int
	PolicyName    string
	Behaviour     string // "block", "warn", "alert"
}

type policyCache struct {
	policies                     []types.Policy
	auditPolicies                map[string]*types.AuditPolicy
	compiledRules                map[string]*regexp.Regexp
	hasAuditRules                bool
	blockedHosts                 []mcp.BlockedHostRule
	blockedModels                []mcp.BlockedModelRule
	ignorePhraseMatchersByPolicy map[string]*ignorePhraseMatcher // keyed by policy name, pre-compiled
	// anomalyByPolicy maps policy ID (== policy name) to its anomaly config.
	// Only policies with anomaly detection enabled appear here.
	anomalyByPolicy map[string]*anomalyCfg
	// rejectedLLMSites holds browser LLM sites marked Rejected in Audit Data, with who each block applies to.
	rejectedLLMSites map[string]auditScope
	// rejectedAIAgents maps names of AI agents marked Rejected in Audit Data to their row and scope.
	rejectedAIAgents map[string]rejectedAgent
	// rejectedSkills maps skill names marked Rejected in Audit Data to their per-agent rows and scope.
	rejectedSkills map[string][]rejectedSkill
	lastFetched    time.Time
	mu             sync.RWMutex
}

// collectionTag represents a single key-value tag on a collection
type collectionTag struct {
	KeyName string `json:"keyName"`
	Value   string `json:"value"`
}

// collectionTagsCache caches collection tags keyed by host name
type collectionTagsCache struct {
	byHostName  map[string]map[string]string // hostName -> tagKey -> tagValue
	lastFetched time.Time
	mu          sync.RWMutex
}

type mcpListCache struct {
	mcpAllowedList []types.McpAllowedList
	lastFetched    time.Time
	mu             sync.RWMutex
}

// Service handles payload validation using akto-gateway library
type Service struct {
	messages              *localization.Resolver
	config                *config.Config
	dbClient              *dbabstractor.Client
	processor             mcp.RequestProcessor // Default processor (skipThreat=false)
	logger                *zap.Logger
	cache                 *policyCache
	mcpListCache          *mcpListCache
	collectionTagsCache   *collectionTagsCache
	sessionMgr            *session.SessionManager // Our session manager implementation for session tracking
	anomalyDetector       *session.AnomalyDetector
	schemaFetcher         *SchemaFetcher
	skipPaths             *pathSkipper
	policyRefreshGroup    singleflight.Group
	allowlistRefreshGroup singleflight.Group
	threatAPIClient       *threatapi.Client
	orgEmailDomains       atomic.Pointer[[]string] // email domains of this account's users, refreshed daily
	orgDomainsLoadedAt    time.Time                // last successful domain fetch, used only inside loadPolicies
	// redactionCache holds display redactions for POST /api/redact/payloads; nil when disabled.
	redactionCache *mcp.RedactionCache
	// displayRedactor masks one payload; mcp.RedactForDisplay, replaceable in tests.
	displayRedactor func(ctx context.Context, payload string) mcp.DisplayRedaction
	// intentStore keeps first-prompt records; nil without Redis.
	intentStore     *intent.Store
	intentExtractor *intent.Extractor
}

// NewService creates a new validator service
func NewService(cfg *config.Config, logger *zap.Logger) (*Service, error) {
	// Create database abstractor client
	dbClient := dbabstractor.NewClient(logger)

	// Create validator
	validator := mcp.NewPolicyValidator()

	// Create ingestor (can be nil if not using ingestion)
	var ingestor mcp.DataIngestor = nil

	// Create session manager (can be nil if not using sessions)
	var sessionMgr mcp.SessionManagerInterface = nil

	// Create default processor with validator, ingestor, and sessionManager
	// Note: skipThreat is now controlled per-request via API parameter, not at service level
	// Default processor created with skipThreat=false (will report threats)
	// Per-request processors will be created on-demand with the requested skipThreat value
	defaultProcessor := mcp.NewCommonMCPProcessor(
		validator,
		ingestor,
		sessionMgr,
		"",    // sessionID - empty for our use case
		"",    // projectName - empty for our use case
		false, // skipThreat - default to false, will be overridden per-request if needed
	)

	// Initialize session manager if enabled
	var sessionManager *session.SessionManager
	if cfg.SessionEnabled && cfg.DatabaseAbstractorURL != "" && cfg.ThreatBackendURL != "" {
		syncInterval := time.Duration(cfg.SessionSyncIntervalMin) * time.Minute
		var err error
		sessionManager, err = session.NewSessionManager(
			cfg.DatabaseAbstractorURL,
			cfg.DatabaseAbstractorToken,
			cfg.ThreatBackendURL,
			cfg.ThreatBackendToken,
			syncInterval,
			logger,
		)
		if err != nil {
			logger.Warn("Failed to initialize session manager", zap.Error(err))
			sessionManager = nil
		} else {
			sessionManager.Start()
			logger.Info("Session manager started",
				zap.Duration("syncInterval", syncInterval),
				zap.String("cyborgURL", cfg.DatabaseAbstractorURL),
				zap.String("tbsURL", cfg.ThreatBackendURL))
		}
	}

	schemaFetcher := NewSchemaFetcher(dbClient, time.Duration(cfg.PolicyRefreshIntervalMin)*time.Minute, logger)

	skipPaths := newPathSkipper(cfg.SkipPaths, logger)
	if skipPaths.enabled() {
		logger.Info("Guardrails path skip enabled", zap.String("GUARDRAILS_SKIP_PATHS", skipPaths.rawConfig))
	}

	// Initialize anomaly detector (stateless Redis client; per-policy config is
	// resolved at validate time from the policy cache).
	anomalyDetector := session.NewAnomalyDetector(logger)

	LogFieldMappingStartup()

	svc := &Service{
		config:    cfg,
		dbClient:  dbClient,
		processor: defaultProcessor,
		redactionCache: mcp.NewRedactionCache(cfg.RedactionCacheMaxEntries,
			time.Duration(cfg.RedactionCacheTTLSec)*time.Second, cfg.RedactionCacheMaxPayloadBytes),
		displayRedactor:     mcp.RedactForDisplay,
		logger:              logger,
		cache:               &policyCache{},
		mcpListCache:        &mcpListCache{},
		collectionTagsCache: &collectionTagsCache{byHostName: make(map[string]map[string]string)},
		sessionMgr:          sessionManager,
		anomalyDetector:     anomalyDetector,
		schemaFetcher:       schemaFetcher,
		skipPaths:           skipPaths,
		threatAPIClient:     threatapi.NewClient(),
		intentStore:         intent.NewStore(guardcache.GetRedisClient()),
		intentExtractor:     intent.NewExtractor(),
	}
	if svc.intentStore == nil {
		logger.Warn("First prompt evaluation disabled: no Redis URL configured")
	}
	if cfg.LocalizationEnabled {
		svc.messages = localization.New(localization.NewLingua(), dbClient, localization.AgentGuardTranslator{})
	}
	bp := mcp.GetScanBackpressureSnapshot()
	logger.Info("Scan backpressure breaker active (mcp processor, remote-scanner boundary)",
		zap.Bool("enabled", bp.Enabled),
		zap.Float64("thresholdMs", bp.ThresholdMs),
		zap.Int("minSamples", bp.MinSamples),
		zap.Float64("ttlSeconds", bp.TTLSeconds))
	go func() {
		if _, err := svc.getMcpAllowedHostList(); err != nil {
			logger.Warn("Warm MCP allowlist cache failed", zap.Error(err))
		}
	}()
	go svc.runPolicyRefresher()
	svc.startMcpAllowlistRefresher()
	svc.schemaFetcher.StartRefresher()
	return svc, nil
}

// policyNames extracts policy names for debug logging
func policyNames(policies []types.Policy) []string {
	names := make([]string, 0, len(policies))
	for _, p := range policies {
		name := p.Info.Name
		if name == "" {
			name = "(unnamed)"
		}
		names = append(names, name)
	}
	return names
}

func (s *Service) filterPoliciesByContextSource(policies []types.Policy, contextSource string) []types.Policy {
	s.logger.Debug("filterPoliciesByContextSource - input",
		zap.String("contextSource", contextSource),
		zap.Int("totalPolicies", len(policies)))

	if contextSource == "" {
		s.logger.Debug("filterPoliciesByContextSource - contextSource empty, returning all policies")
		return policies
	}

	if contextSource == string(types.ContextSourceAgentic) {
		filtered := make([]types.Policy, 0)
		for _, policy := range policies {
			if policy.ContextSource == "" || policy.ContextSource == "AGENTIC" {
				filtered = append(filtered, policy)
			}
		}
		s.logger.Debug("filterPoliciesByContextSource - filtered for AGENTIC",
			zap.Int("filteredCount", len(filtered)),
			zap.Strings("policyNames", policyNames(filtered)))
		return filtered
	}

	filtered := make([]types.Policy, 0)
	for _, policy := range policies {
		if policy.ContextSource == contextSource {
			filtered = append(filtered, policy)
		}
	}
	s.logger.Debug("filterPoliciesByContextSource - filtered for specific context",
		zap.String("contextSource", contextSource),
		zap.Int("filteredCount", len(filtered)),
		zap.Strings("policyNames", policyNames(filtered)))
	return filtered
}

// filterPoliciesByMcpServer filters policies by MCP server name.
// Mirrors the logic in PolicyManager.GetPoliciesForMcpServer from the mcp-endpoint-shield library:
// policies with an empty server map are skipped (not configured for any server).
// filterPoliciesByMcpServer filters policies to those applicable to the given MCP server name.
// YAML policies always pass through. If mcpServerName is empty, all policies are returned unchanged.
// MCP/Agent/LLM buckets are matched and negated independently; a name excluded by one bucket can't sneak back in via another (see isExplicitlyExcluded).
func (s *Service) filterPoliciesByMcpServer(policies []types.Policy, mcpServerName string) []types.Policy {
	if mcpServerName == "" {
		return policies
	}
	mcpServerNameLower := strings.ToLower(mcpServerName)
	filtered := make([]types.Policy, 0, len(policies))
	for _, policy := range policies {
		if policy.IsYamlPolicy {
			filtered = append(filtered, policy)
			continue
		}
		if policy.ApplyToAllServers {
			filtered = append(filtered, policy)
			continue
			// if policy.Behaviour == "block" && (policy.ContextSource == "" || policy.ContextSource == "AGENTIC") {
			// 	// block+applyToAll in AGENTIC context: Java resolves the server list — fall through to match
			// } else {
			// 	filtered = append(filtered, policy)
			// 	continue
			// }
		}
		agentConfigured := len(policy.SelectedAgentServers) > 0 || policy.NegatedAgentServers
		mcpConfigured := len(policy.SelectedMcpServers) > 0 || policy.NegatedMcpServers
		llmConfigured := len(policy.SelectedLlmServers) > 0 || policy.NegatedLlmServers
		if !agentConfigured && !mcpConfigured && !llmConfigured {
			continue // not configured for any server
		}
		vetoed := isExplicitlyExcluded(mcpServerNameLower, policy)
		agentMatch := bucketMatches(mcpServerNameLower, policy.SelectedAgentServers, policy.NegatedAgentServers, agentSegmentMatch, true, vetoed)
		mcpMatch := bucketMatches(mcpServerNameLower, policy.SelectedMcpServers, policy.NegatedMcpServers, hostSegmentMatch, false, vetoed)
		llmMatch := bucketMatches(mcpServerNameLower, policy.SelectedLlmServers, policy.NegatedLlmServers, hostSegmentMatch, false, vetoed)
		if agentMatch || mcpMatch || llmMatch {
			filtered = append(filtered, policy)
		}
	}
	return filtered
}

// isExplicitlyExcluded is a global veto: true if the name is excluded in ANY negated bucket, so it can't sneak back in via a different bucket's elimination match.
func isExplicitlyExcluded(mcpServerNameLower string, policy types.Policy) bool {
	if policy.NegatedAgentServers && rawBucketContains(mcpServerNameLower, policy.SelectedAgentServers, agentSegmentMatch, true) {
		return true
	}
	if policy.NegatedMcpServers && rawBucketContains(mcpServerNameLower, policy.SelectedMcpServers, hostSegmentMatch, false) {
		return true
	}
	if policy.NegatedLlmServers && rawBucketContains(mcpServerNameLower, policy.SelectedLlmServers, hostSegmentMatch, false) {
		return true
	}
	return false
}

// wildcardAllServers is the Include-mode "select all" sentinel — matches every name, present and
// future, same as an empty Exclude bucket, but keeps the bucket in Include mode (see frontend DropdownSearch.jsx).
const wildcardAllServers = "__all__"

// bucketMatches: Include mode grants on a positive list match, or on the wildcard sentinel (still
// subject to vetoed, like Exclude's elimination grant below). Exclude mode grants unless this name
// is specifically excluded here, or vetoed by isExplicitlyExcluded (an explicit exclusion elsewhere).
func bucketMatches(mcpServerNameLower string, servers map[string]struct{}, negated bool, segmentMatch func(name, stored string) bool, allowLegacyFallback bool, vetoed bool) bool {
	found := rawBucketContains(mcpServerNameLower, servers, segmentMatch, allowLegacyFallback)
	if !negated {
		if _, wildcard := servers[wildcardAllServers]; wildcard {
			return !vetoed
		}
		return found
	}
	if found {
		return false
	}
	return !vetoed
}

// rawBucketContains reports whether mcpServerNameLower matches any stored value, ignoring Include/Exclude — allowLegacyFallback should be true only for the Agent bucket.
func rawBucketContains(mcpServerNameLower string, servers map[string]struct{}, segmentMatch func(name, stored string) bool, allowLegacyFallback bool) bool {
	for serverName := range servers {
		storedLower := strings.ToLower(serverName)
		if allowLegacyFallback && strings.Contains(storedLower, ".") {
			// Legacy compound key (e.g. "cursor.filesystem") can't be type-attributed, so fall back to loose matching.
			if looseServerMatch(mcpServerNameLower, storedLower) {
				return true
			}
			continue
		}
		if segmentMatch(mcpServerNameLower, storedLower) {
			return true
		}
	}
	return false
}

// canonicalServerToken normalizes agent/server identifiers for policy matching.
// HttpProxyAction lowercases Host and maps underscores to hyphens before
// guardrails sees them; inventory and policy UI often keep AWS/runtime
// underscores. Treat the two spellings as equivalent at match time.
func canonicalServerToken(s string) string {
	return strings.ReplaceAll(strings.ToLower(s), "_", "-")
}

// looseServerMatch is the pre-type-scoping exact/suffix/contains match, kept as a fallback for legacy compound keys.
func looseServerMatch(nameLower, storedLower string) bool {
	nameLower = canonicalServerToken(nameLower)
	storedLower = canonicalServerToken(storedLower)
	if storedLower == nameLower {
		return true
	}
	if strings.HasSuffix(nameLower, "."+storedLower) {
		return true
	}
	if strings.Contains(nameLower, "."+storedLower+".") {
		return true
	}
	return false
}

// agentSegmentMatch checks storedLower against the clientType segment of "{deviceLabel}.{clientType}.{host}".
func agentSegmentMatch(nameLower, storedLower string) bool {
	nameLower = canonicalServerToken(nameLower)
	storedLower = canonicalServerToken(storedLower)
	if nameLower == storedLower {
		return true
	}
	if strings.HasPrefix(nameLower, storedLower+".") {
		return true
	}
	if strings.Contains(nameLower, "."+storedLower+".") {
		return true
	}

	if strings.HasSuffix(nameLower, ".ai-agent."+storedLower) {
		return true
	}
	return false
}

// hostSegmentMatch checks storedLower against the trailing host segment of "{deviceLabel}.{clientType}.{host}".
func hostSegmentMatch(nameLower, storedLower string) bool {
	nameLower = canonicalServerToken(nameLower)
	storedLower = canonicalServerToken(storedLower)
	if nameLower == storedLower {
		return true
	}
	if strings.HasSuffix(nameLower, "."+storedLower) {
		return true
	}
	return false
}

// deviceLabelFromMcpServerName extracts the device label from an MCP server name of the form
// "{deviceLabel}.{clientType}.{host}" — the first dot-delimited segment. Returns "" if
// mcpServerName is empty or has no dot.
func deviceLabelFromMcpServerName(mcpServerName string) string {
	if i := strings.IndexByte(mcpServerName, '.'); i > 0 {
		return mcpServerName[:i]
	}
	return ""
}

// deviceIDsContain reports whether ids contains label, compared case-insensitively.
//
// Whole-string still: no prefix, suffix or substring matching, so a device label lifted off a
// Host header can never widen its own scope. Only the casing is forgiven, because the two
// sides of this comparison are minted independently and their casing drifts:
//
//   - applyToDeviceIds comes from module_info.name, which is frozen when the document is
//     created (the heartbeat upsert keys on it) — so it preserves the email casing of that
//     moment, e.g. "AlexTaylor" from Alex.Taylor@corp.com.
//   - The label is re-derived from the CURRENT login on every session, and the browser
//     extension prefers the page-detected account over the Chrome profile one — so the same
//     person now sends "alextaylor" from alex.taylor@corp.com.
//
// Compared exactly, that mismatch silently drops a targeted policy: it is filtered out before
// any detector runs, so the traffic is never inspected and nothing is reported. Matching the
// way every other identity comparison here already does (findUserMetadataByEmail,
// isServerApproved, and the dashboard's lowercased device tags) keeps the same person matched
// across a casing change.
func deviceIDsContain(ids []string, label string) bool {
	if label == "" {
		return false
	}
	label = collapseDashes(label)
	for _, id := range ids {
		if strings.EqualFold(collapseDashes(id), label) {
			return true
		}
	}
	return false
}

// collapseDashes folds dash runs, as hooks dash each byte of a non-ASCII name ("rohan---s" vs "rohan-s").
func collapseDashes(s string) string {
	for strings.Contains(s, "--") {
		s = strings.ReplaceAll(s, "--", "-")
	}
	return s
}

// filterPoliciesByDevice filters device/user-targeted policies, combining two independent ways a
// request can be confirmed as targeted: the device label embedded in the MCP server name
// ("{deviceLabel}.{clientType}.{host}") matched against ApplyToDeviceIds, or the installer-supplied
// user email header (x-akto-installer-user_email) matched against the policy's UserMetadata rows —
// these are the two independent picks the dashboard offers ("Devices" vs. "Users"), so a match on
// either is sufficient. A policy is targeted when either ApplyToDeviceIds is non-nil or UserMetadata
// is non-empty; when neither is configured, the policy applies to everyone.
//
// ApplyToDeviceIds already has device/tag Include-vs-Exclude baked in server-side, so labelMatched
// needs no further negation. UserMetadata has no such resolution, so NegatedTargetUserNames is
// applied here instead, against the actual request's email.
func (s *Service) filterPoliciesByDevice(policies []types.Policy, mcpServerName string, headers map[string]string) []types.Policy {
	deviceLabel := deviceLabelFromMcpServerName(mcpServerName)
	email := ""
	emailResolved := false

	filtered := make([]types.Policy, 0, len(policies))
	for _, p := range policies {
		targeted := p.ApplyToDeviceIds != nil || len(p.UserMetadata) > 0
		if !targeted {
			filtered = append(filtered, p)
			continue
		}

		labelMatched := deviceIDsContain(p.ApplyToDeviceIds, deviceLabel)

		emailMatched := false
		if len(p.UserMetadata) > 0 {
			if !emailResolved {
				email = session.ExtractInstallerUserEmail(headers)
				emailResolved = true
			}
			if email != "" {
				emailMatched = findUserMetadataByEmail(p.UserMetadata, email) != nil
			}
			// Negate OUTSIDE the email guard: an unidentified request is, by definition, not one
			// of the excluded people, so an Exclude list must still cover it. Negating only when
			// an email resolved would drop the policy for every client that sends no
			// x-akto-installer-user_email header (Claude Desktop, mirrored traffic) — failing
			// open on exactly the requests nobody has vouched for.
			if p.NegatedTargetUserNames {
				emailMatched = !emailMatched
			}
		}

		matched := labelMatched || emailMatched
		s.logger.Debug("filterPoliciesByDevice - decision",
			zap.String("policy", p.Info.Name),
			zap.String("mcpServerName", mcpServerName),
			zap.String("deviceLabel", deviceLabel),
			zap.Strings("applyToDeviceIds", p.ApplyToDeviceIds),
			zap.String("email", email),
			zap.Bool("labelMatched", labelMatched),
			zap.Bool("emailMatched", emailMatched),
			// Without this, an emailMatched=true on a policy whose user list does NOT contain the
			// request's email is indistinguishable from a bug — it's the Exclude list working.
			zap.Bool("negatedTargetUserNames", p.NegatedTargetUserNames),
			zap.Bool("matched", matched))
		if matched {
			filtered = append(filtered, p)
		}
	}
	return filtered
}

// findUserMetadataByEmail returns the first UserMetadata row matching email case-insensitively,
// or nil if none match. UserEmail is the field to match on, but a row whose pick never resolved
// to an identity doc carries no email at all: GuardrailPoliciesAction synthesizes it with
// setUserEmail(moduleInfoEmailsByUsername.get(userName)), which is null whenever module_info has
// no entry under that exact username — and the dashboard offers email-shaped usernames as picks,
// so the address is often sitting in UserName instead.
//
// Such a row can never match on UserEmail, which silently inverts the policy: an Include list
// matches nobody and enforces nothing, while an Exclude list turns "matched nobody" into "matches
// everybody" and exempts nobody. Both leave the targeted people getting the opposite of what was
// configured, with the dashboard still showing the selection (it reads back UserName, which is
// present). Falling back to UserName only when UserEmail is empty recovers those rows without
// widening a row that does carry an email — there, UserEmail stays the single source of truth.
func findUserMetadataByEmail(rows []types.AgenticUsers, email string) *types.AgenticUsers {
	for i := range rows {
		if strings.EqualFold(rows[i].UserEmail, email) {
			return &rows[i]
		}
		if rows[i].UserEmail == "" && strings.EqualFold(rows[i].UserName, email) {
			return &rows[i]
		}
	}
	return nil
}

// filterApprovedServers drops "approval"-behaviour policies whose target server already has a
// valid (non-expired) entry in the policy's ApprovedServers list. Bypassing the policy here
// means its detectors never run in ProcessRequestParallel — so an approved server is allowed
// through with no block and no threat report. Only "approval" policies are affected; block/
// warn/alert policies always pass through unchanged.
func (s *Service) filterApprovedServers(policies []types.Policy, mcpServerName string) []types.Policy {
	if mcpServerName == "" {
		return policies
	}
	now := time.Now().Unix()
	filtered := make([]types.Policy, 0, len(policies))
	for _, p := range policies {
		if strings.EqualFold(p.Behaviour, "approval") && isServerApproved(p.ApprovedServers, mcpServerName, now) {
			s.logger.Info("filterApprovedServers - bypassing policy for approved server",
				zap.String("policy", p.Info.Name),
				zap.String("mcpServerName", mcpServerName))
			continue
		}
		filtered = append(filtered, p)
	}
	return filtered
}

// browserUserEmail returns the browser-user-email tag value; "" when missing, null or unparseable.
func browserUserEmail(tag string) string {
	var m map[string]json.RawMessage
	if tag == "" || json.Unmarshal([]byte(tag), &m) != nil {
		return ""
	}
	var email string
	_ = json.Unmarshal(m[tagKeyBrowserUserEmail], &email)
	return strings.TrimSpace(email)
}

// browserAccountType classifies a browser request by browser-user-email only.
func (s *Service) browserAccountType(tag string) (accountType, source, domain string) {
	email := browserUserEmail(tag)
	return s.classifyEmail(email), "browserUserEmail", emailDomain(email)
}

// emailDomain returns the lowercased domain of an email for logging, so full addresses never reach the logs.
func emailDomain(email string) string {
	if i := strings.LastIndex(email, "@"); i >= 0 {
		return strings.ToLower(email[i+1:])
	}
	return ""
}

// proxyRequest returns the host and Authorization header from fullRequest.
func proxyRequest(fullRequest string) (host, authorization string) {
	if fullRequest == "" {
		return "", ""
	}
	var fr struct {
		Host    string     `json:"host"`
		Headers [][]string `json:"headers"`
	}
	_ = json.Unmarshal([]byte(fullRequest), &fr)
	for _, h := range fr.Headers {
		if len(h) == 2 && strings.EqualFold(h[0], "authorization") {
			return fr.Host, h[1]
		}
	}
	return fr.Host, ""
}

// openAITokenEmail reads the profile email from an OpenAI JWT; unverified as OpenAI rejects forged tokens.
func openAITokenEmail(authorization string) string {
	scheme, token, ok := strings.Cut(strings.TrimSpace(authorization), " ")
	parts := strings.Split(token, ".")
	if !ok || !strings.EqualFold(scheme, "Bearer") || len(parts) != 3 {
		return ""
	}
	raw, err := base64.RawURLEncoding.DecodeString(strings.TrimRight(parts[1], "="))
	if err != nil {
		return ""
	}
	var claims struct {
		Profile struct {
			Email string `json:"email"`
		} `json:"https://api.openai.com/profile"`
	}
	if json.Unmarshal(raw, &claims) != nil {
		return ""
	}
	return strings.TrimSpace(claims.Profile.Email)
}

// orgDomains returns the cached work email domains, nil until the first fetch.
func (s *Service) orgDomains() []string {
	if d := s.orgEmailDomains.Load(); d != nil {
		return *d
	}
	return nil
}

// orgDomainsRefreshInterval is how often team email domains are re-fetched; team changes are rare.
const orgDomainsRefreshInterval = 24 * time.Hour

// loadOrgEmailDomains caches the account's email domains; on failure the old list stays.
func (s *Service) loadOrgEmailDomains() {
	domains, err := s.dbClient.FetchOrgEmailDomains()
	if err != nil {
		s.logger.Warn("Org email domains fetch failed, keeping previous list and retrying on next policy refresh", zap.Error(err))
		return
	}
	s.orgEmailDomains.Store(&domains)
	s.orgDomainsLoadedAt = time.Now()
	s.logger.Info("Work email domains for personal-account policies",
		zap.String("accountId", auth.AccountIDFromServiceToken()),
		zap.Strings("orgEmailDomains", domains))
}

// requestAccountType resolves browser requests via browser-user-email and everything else via the proxy token email.
func (s *Service) requestAccountType(tag, fullRequest string) (accountType, source, domain string, browser bool) {
	if mcp.IsBrowserExtensionRequest(tag) {
		accountType, source, domain = s.browserAccountType(tag)
		return accountType, source, domain, true
	}
	accountType, domain = s.proxyTokenAccountType(fullRequest)
	return accountType, "proxyToken", domain, false
}

// proxyTokenAccountType classifies the OpenAI token email in endpoint shield's fullRequest; ChatGPT without a token is personal.
func (s *Service) proxyTokenAccountType(fullRequest string) (accountType, domain string) {
	host, authorization := proxyRequest(fullRequest)
	if authorization == "" && strings.EqualFold(host, "chatgpt.com") {
		return accountTypePersonal, ""
	}
	email := openAITokenEmail(authorization)
	return s.classifyEmail(email), emailDomain(email)
}

// classifyEmail: an email on this account's mapped org domain is work, any other email is personal, no email is work.
func (s *Service) classifyEmail(email string) string {
	local, domain, ok := strings.Cut(email, "@")
	if !ok || local == "" || domain == "" || strings.Contains(domain, "@") {
		return accountTypeEnterprise
	}
	if slices.Contains(s.orgDomains(), strings.ToLower(domain)) {
		return accountTypeEnterprise
	}
	return accountTypePersonal
}

// filterPoliciesByAccountType keeps SkipEnterpriseAccounts policies only for requests resolved as personal.
func (s *Service) filterPoliciesByAccountType(policies []types.Policy, valCtx *mcp.ValidationContext) []types.Policy {
	if !slices.ContainsFunc(policies, func(p types.Policy) bool { return p.SkipEnterpriseAccounts }) {
		return policies
	}
	accountType, source, domain, browser := s.requestAccountType(valCtx.Tag, valCtx.FullRequest)
	skip := accountType != accountTypePersonal
	filtered := make([]types.Policy, 0, len(policies))
	var scoped []string
	for _, p := range policies {
		if p.SkipEnterpriseAccounts {
			scoped = append(scoped, p.Info.Name)
			if skip {
				continue
			}
		}
		filtered = append(filtered, p)
	}
	decision := "apply"
	if skip {
		decision = "skip"
	}
	s.logger.Info("[ACCOUNT_TYPE] Work & Personal Accounts - decision",
		zap.String("decision", decision),
		zap.String("path", valCtx.Endpoint),
		zap.Bool("browser", browser),
		zap.String("accountType", accountType),
		zap.String("accountTypeSource", source),
		zap.String("emailDomain", domain),
		zap.Bool("orgDomainsConfigured", len(s.orgDomains()) > 0),
		zap.Strings("personalOnlyPolicies", scoped))
	return filtered
}

// policiesByName returns the policies named in the comma-separated policyName (case-insensitive).
func policiesByName(policies []types.Policy, policyName string) []types.Policy {
	wanted := make(map[string]struct{})
	for _, name := range strings.Split(policyName, ",") {
		if name = strings.ToLower(strings.TrimSpace(name)); name != "" {
			wanted[name] = struct{}{}
		}
	}
	if len(wanted) == 0 {
		return nil
	}
	named := make([]types.Policy, 0, len(wanted))
	for _, p := range policies {
		if _, ok := wanted[strings.ToLower(strings.TrimSpace(p.Info.Name))]; ok {
			named = append(named, p)
		}
	}
	return named
}

// enforcedPolicies returns the policies to enforce on a request, and false when the request names
// policies (policyName, e.g. from a LiteLLM akto_vxlan_id directive) but none of them is an active
// policy: the caller then applies no guardrails at all. Named active policies are always enforced,
// whatever their context source or server/device/user/account/approval scope. Without a name it is
// the policies in scope for the request.
func (s *Service) enforcedPolicies(policies []types.Policy, valCtx *mcp.ValidationContext, policyName string) ([]types.Policy, bool) {
	if strings.TrimSpace(policyName) == "" {
		return s.applicablePolicies(policies, valCtx), true
	}
	// s.cache.policies holds every active policy, across context sources.
	s.cache.mu.RLock()
	named := policiesByName(s.cache.policies, policyName)
	s.cache.mu.RUnlock()
	if len(named) == 0 {
		s.logger.Warn("enforcedPolicies - no active policy matches the requested names, applying no guardrails",
			zap.String("policyName", policyName))
		return nil, false
	}
	return named, true
}

func (s *Service) applicablePolicies(policies []types.Policy, valCtx *mcp.ValidationContext) []types.Policy {
	policies = s.filterPoliciesByMcpServer(policies, valCtx.McpServerName)
	policies = s.filterPoliciesByDevice(policies, valCtx.McpServerName, valCtx.RequestHeaders)
	policies = s.filterPoliciesByAccountType(policies, valCtx)
	// Bypass "approval" policies whose server is already approved (allow, no threat).
	return s.filterApprovedServers(policies, valCtx.McpServerName)
}

func (s *Service) HasApplicablePolicies(contextSource, requestHeaders, tag string) (bool, error) {
	applicable, err := s.applicablePoliciesFor(contextSource, requestHeaders, tag)
	return len(applicable) > 0, err
}

// ApplicablePoliciesFingerprint identifies the policies that apply to a caller, content included:
// it changes when a policy is edited, added or removed, or stops applying. /api/validate/file keys
// its verdict cache on it, so a policy change reaches a remembered file at once.
func (s *Service) ApplicablePoliciesFingerprint(contextSource, requestHeaders, tag string) (string, error) {
	applicable, err := s.applicablePoliciesFor(contextSource, requestHeaders, tag)
	if err != nil {
		return "", err
	}
	encoded, err := json.Marshal(applicable)
	if err != nil {
		return "", fmt.Errorf("failed to encode policies: %w", err)
	}
	sum := sha256.Sum256(encoded)
	return hex.EncodeToString(sum[:]), nil
}

// applicablePoliciesFor resolves the policies that apply to a caller from what a file request
// carries; only McpServerName, RequestHeaders and Tag are read by the filters.
func (s *Service) applicablePoliciesFor(contextSource, requestHeaders, tag string) ([]types.Policy, error) {
	policies, _, compiledRules, _, err := s.getCachedPolicies(contextSource)
	if err != nil {
		return nil, fmt.Errorf("failed to load policies: %w", err)
	}
	valCtx := s.validationContextFromParams(&models.ValidateRequestParams{
		ContextSource:  contextSource,
		RequestHeaders: requestHeaders,
		Tag:            tag,
	}, "", "", "", "HasApplicablePolicies", nil, compiledRules)

	applicable := s.applicablePolicies(policies, valCtx)
	s.logger.Debug("applicablePoliciesFor - resolved",
		zap.String("contextSource", contextSource),
		zap.String("mcpServerName", valCtx.McpServerName),
		zap.Int("candidateCount", len(policies)),
		zap.Int("applicableCount", len(applicable)),
		zap.Strings("applicablePolicies", policyNames(applicable)))
	return applicable, nil
}

// isServerApproved reports whether mcpServerName has a currently-valid approval entry.
// serverId is matched exactly (case-insensitive) — it is stored as the same device-prefixed
// host the threat event uses, which is exactly valCtx.McpServerName. Mode ALWAYS is always
// valid; DURATION is valid while now < expiredAt (epoch seconds); COUNT while expiredAfter > 0
// (Phase 2: decrement handled elsewhere).
func isServerApproved(approved []types.ApprovedServer, mcpServerName string, now int64) bool {
	for _, a := range approved {
		if !strings.EqualFold(a.ServerId, mcpServerName) {
			continue
		}
		switch strings.ToUpper(a.Mode) {
		case "ALWAYS":
			return true
		case "DURATION":
			if a.ExpiredAt > now {
				return true
			}
		case "COUNT":
			if a.ExpiredAfter > 0 {
				return true
			}
		}
	}
	return false
}

// behaviourHumanApproval is Argus's per-call pending/poll behaviour — distinct from
// Atlas's "approval" (filterApprovedServers/isServerApproved above), untouched by this.
const behaviourHumanApproval = "human_approval"

// resolveHumanApprovalPolicyName returns the first policy's name whose behaviour is
// "human_approval" (first-match-wins if more than one applies).
func resolveHumanApprovalPolicyName(policies []types.Policy) string {
	name, _ := resolveHumanApprovalPolicy(policies)
	return name
}

// resolveHumanApprovalPolicy returns the name and configured severity of the first
// human_approval policy in the (already-filtered) applicable list — first-match-wins,
// same caveat as resolveHumanApprovalPolicyName.
func resolveHumanApprovalPolicy(policies []types.Policy) (name, severity string) {
	for _, p := range policies {
		if strings.EqualFold(p.Behaviour, behaviourHumanApproval) {
			return p.Info.Name, p.Severity
		}
	}
	return "", ""
}

// CreateHumanApprovalActivity records a pending Human Approval activity and returns its
// activity id (self-generated UUID, used as refId). Reports via mcp.ReportThreat like every
// other verdict in this file (see reportAndBlockHost); akto-gateway/mcp-endpoint-shield sets
// Status=HUMAN_APPROVAL/HumanResponse=PENDING automatically for this behaviour. Fire-and-forget:
// the id is returned before the write completes, matching every other ReportThreat call site.
func (s *Service) CreateHumanApprovalActivity(ctx context.Context, policies []types.Policy, valCtx *mcp.ValidationContext, params *models.ValidateRequestParams, payloadToValidate, sessionID string, resultMetadata types.ThreatMetadata) string {
	policyName, policySeverity := resolveHumanApprovalPolicy(policies)

	activityID := uuid.NewString()

	metadata := resultMetadata
	metadata.PolicyName = policyName
	if metadata.Severity == "" {
		metadata.Severity = policySeverity
	}
	if metadata.RuleViolated == "" {
		metadata.RuleViolated = "HumanApproval"
	}

	go func() {
		err := mcp.ReportThreat(
			context.Background(),
			payloadToValidate,
			valCtx.ResponsePayload,
			metadata,
			params.IP,
			params.Path,
			params.Method,
			valCtx.RequestHeaders,
			valCtx.ResponseHeaders,
			valCtx.StatusCode,
			valCtx.ContextSource,
			valCtx.McpServerName,
			sessionID,
			behaviourHumanApproval,
			activityID,
		)
		if err != nil {
			s.logger.Warn("CreateHumanApprovalActivity - failed to report human approval event",
				zap.String("activityId", activityID),
				zap.String("policy", policyName),
				zap.Error(err))
		}
	}()

	return activityID
}

// shouldCreatePendingApproval reports whether result needs to become a pending Human
// Approval activity instead of being returned as-is.
func shouldCreatePendingApproval(result *mcp.ValidationResult) bool {
	return result != nil && !result.Allowed && strings.EqualFold(result.Behaviour, behaviourHumanApproval)
}

// pendingIfHumanApproval turns a blocked result into a pending Human Approval activity when
// its Behaviour is "human_approval" — lets the pre-engine guard checks (personal-account,
// blocked-host) participate in the same pending/poll flow as the main rule engine.
func (s *Service) pendingIfHumanApproval(ctx context.Context, result *mcp.ValidationResult, policies []types.Policy, valCtx *mcp.ValidationContext, params *models.ValidateRequestParams, payloadToValidate, sessionID string) (*mcp.ValidationResult, string) {
	if !shouldCreatePendingApproval(result) {
		return result, ""
	}
	return result, s.CreateHumanApprovalActivity(ctx, policies, valCtx, params, payloadToValidate, sessionID, result.Metadata)
}

// CheckHumanApprovalStatus looks up activityID's current decision. Pure read, no policy
// re-evaluation. Not-found (write not yet landed) is reported the same as PENDING.
func (s *Service) CheckHumanApprovalStatus(ctx context.Context, activityID string) (*models.ApprovalPollResponse, error) {
	status, err := s.threatAPIClient.CheckHumanApprovalStatus(ctx, activityID)
	if err != nil {
		return nil, err
	}
	return buildApprovalPollResponse(activityID, status), nil
}

// buildApprovalPollResponse maps a raw threatapi.ApprovalStatus onto the wire response.
func buildApprovalPollResponse(activityID string, status *threatapi.ApprovalStatus) *models.ApprovalPollResponse {
	resp := &models.ApprovalPollResponse{
		Behaviour:  behaviourHumanApproval,
		ActivityID: activityID,
	}

	humanResponse := ""
	if status != nil {
		humanResponse = strings.ToUpper(status.HumanResponse)
	}

	switch humanResponse {
	case "APPROVED":
		resp.Allowed = true
		resp.Status = "approved"
	case "BLOCKED":
		resp.Allowed = false
		resp.Status = "blocked"
	default:
		// PENDING, or not found yet (async write still in flight) — treat the same.
		resp.Allowed = false
		resp.Status = "pending"
	}
	return resp
}

func (s *Service) getMcpAllowedHostList() ([]types.McpAllowedList, error) {
	s.mcpListCache.mu.RLock()
	if !s.mcpListCache.lastFetched.IsZero() {
		list := s.mcpListCache.mcpAllowedList
		s.mcpListCache.mu.RUnlock()
		return list, nil
	}
	s.mcpListCache.mu.RUnlock()

	_, err, _ := s.allowlistRefreshGroup.Do("mcp-allowlist", func() (interface{}, error) {
		return nil, s.refreshMcpAllowlist()
	})
	if err != nil {
		s.logger.Error("Failed to fetch MCP allowlist from database-abstractor", zap.Error(err))
		return nil, err
	}

	s.mcpListCache.mu.RLock()
	defer s.mcpListCache.mu.RUnlock()
	return s.mcpListCache.mcpAllowedList, nil
}

func (s *Service) refreshMcpAllowlist() error {
	rawResp, err := s.dbClient.FetchMcpAllowedHostList()
	if err != nil {
		return err
	}

	var mcpHostAllowedList struct {
		McpAllowlist []types.McpAllowedList `json:"mcpAllowlist"`
	}
	if err := json.Unmarshal(rawResp, &mcpHostAllowedList); err != nil {
		return fmt.Errorf("failed to unmarshal outer response: %w", err)
	}

	s.mcpListCache.mu.Lock()
	s.mcpListCache.mcpAllowedList = mcpHostAllowedList.McpAllowlist
	s.mcpListCache.lastFetched = time.Now()
	s.mcpListCache.mu.Unlock()
	s.logger.Info("MCP allowlist cache refreshed", zap.Int("count", len(mcpHostAllowedList.McpAllowlist)))
	return nil
}

func (s *Service) startMcpAllowlistRefresher() {
	interval := time.Duration(s.config.McpAllowedListRefreshIntervalMin) * time.Minute
	if interval <= 0 {
		interval = time.Minute
	}
	go func() {
		ticker := time.NewTicker(interval)
		defer ticker.Stop()
		for range ticker.C {
			if err := s.refreshMcpAllowlist(); err != nil {
				s.logger.Warn("MCP allowlist refresh failed, keeping previously cached list", zap.Error(err))
			}
		}
	}()
}

// getCachedPolicies serves policies from the cache, which is kept fresh by
// runPolicyRefresher. Requests never wait on a refresh; they only block when the
// cache has never been loaded (e.g. right after startup), since there is nothing to serve.
func (s *Service) getCachedPolicies(contextSource string) ([]types.Policy, map[string]*types.AuditPolicy, map[string]*regexp.Regexp, bool, error) {
	s.cache.mu.RLock()
	if !s.cache.lastFetched.IsZero() {
		// Filter policies by contextSource from cached data
		filteredPolicies := s.filterPoliciesByContextSource(s.cache.policies, contextSource)
		auditPolicies := s.cache.auditPolicies
		compiledRules := s.cache.compiledRules
		hasAuditRules := s.cache.hasAuditRules
		lastFetched := s.cache.lastFetched
		totalPoliciesCount := len(s.cache.policies)
		// RUnlock so that multiple goroutines can read the cached policies
		s.cache.mu.RUnlock()
		s.logger.Debug("Using cached policies",
			zap.Time("lastFetched", lastFetched),
			zap.String("contextSource", contextSource),
			zap.Int("totalPoliciesCount", totalPoliciesCount),
			zap.Int("filteredPoliciesCount", len(filteredPolicies)))
		return filteredPolicies, auditPolicies, compiledRules, hasAuditRules, nil
	}
	s.cache.mu.RUnlock()

	// Cache never loaded, join (or start) the in-flight load.
	bundle, err := s.loadPolicies()
	if err != nil {
		return nil, nil, nil, false, err
	}
	filteredPolicies := s.filterPoliciesByContextSource(bundle.policies, contextSource)
	return filteredPolicies, bundle.auditPolicies, bundle.compiledRules, bundle.hasAuditRules, nil
}

// loadPolicies refreshes the policy cache, coalescing concurrent callers into one fetch.
func (s *Service) loadPolicies() (*policyRefreshResult, error) {
	v, err, _ := s.policyRefreshGroup.Do("guardrail-policies", func() (interface{}, error) {
		// Load domains before policies at startup, then refresh daily.
		if time.Since(s.orgDomainsLoadedAt) >= orgDomainsRefreshInterval {
			s.loadOrgEmailDomains()
		}
		policies, auditPolicies, compiledRules, hasAuditRules, err := s.refreshPolicies()
		if err != nil {
			return nil, err
		}
		return &policyRefreshResult{
			policies:      policies,
			auditPolicies: auditPolicies,
			compiledRules: compiledRules,
			hasAuditRules: hasAuditRules,
		}, nil
	})
	if err != nil {
		return nil, err
	}
	return v.(*policyRefreshResult), nil
}

// runPolicyRefresher loads policies immediately and then refreshes them every
// POLICY_REFRESH_INTERVAL_MIN. On failure the previous policies stay in the cache.
func (s *Service) runPolicyRefresher() {
	refreshInterval := time.Duration(s.config.PolicyRefreshIntervalMin) * time.Minute
	if refreshInterval <= 0 {
		refreshInterval = time.Minute
	}
	ticker := time.NewTicker(refreshInterval)
	defer ticker.Stop()
	for {
		if _, err := s.loadPolicies(); err != nil {
			s.logger.Warn("Policy refresh failed, keeping previously cached policies", zap.Error(err))
		}
		<-ticker.C
	}
}

// refreshPolicies fetches fresh policies from database and updates the cache
// Fetches ALL policies without filtering by contextSource.
// The fetch runs without holding the cache lock so readers keep using the
// current policies; the write lock is held only to swap in the new set.
func (s *Service) refreshPolicies() ([]types.Policy, map[string]*types.AuditPolicy, map[string]*regexp.Regexp, bool, error) {
	s.logger.Info("Refreshing policies cache - fetching ALL policies")

	policies, auditPolicies, compiledRules, hasAuditRules, blockedHostRules, ignorePhraseMatchersByPolicy, anomalyMap, decisions, err := s.fetchAndParsePolicies()
	if err != nil {
		return nil, nil, nil, false, err
	}
	blockedModelRules := mcp.CompileBlockedModelRules(policies)
	s.logger.Info("[BLOCKED_MODEL] compiled blocked-model rules from policies",
		zap.Int("ruleCount", len(blockedModelRules)),
		zap.Strings("patterns", mcp.BlockedModelPatterns(blockedModelRules)))

	s.cache.mu.Lock()
	defer s.cache.mu.Unlock()

	// Update cache with ALL policies
	s.cache.policies = policies
	s.cache.auditPolicies = auditPolicies
	s.cache.compiledRules = compiledRules
	s.cache.hasAuditRules = hasAuditRules
	s.cache.blockedHosts = blockedHostRules
	s.cache.blockedModels = blockedModelRules
	s.cache.anomalyByPolicy = anomalyMap
	s.cache.ignorePhraseMatchersByPolicy = ignorePhraseMatchersByPolicy
	s.cache.rejectedLLMSites = decisions.llmSites
	s.cache.rejectedAIAgents = decisions.agents
	s.cache.rejectedSkills = decisions.skills
	s.cache.lastFetched = time.Now()

	s.logger.Info("Policy cache refreshed with ALL policies",
		zap.Int("policiesCount", len(policies)),
		zap.Int("auditPoliciesCount", len(auditPolicies)),
		zap.Time("lastFetched", s.cache.lastFetched))
	// A 0 here means no Rejected AGENT_SKILL rows came back, so no Skill call can be blocked.
	s.logger.Info("[SkillCheck] rejected skills loaded from audit data",
		zap.Int("rejectedSkillNamesCount", len(decisions.skills)),
		zap.Strings("rejectedSkillNames", rejectedSkillNames(decisions.skills)))

	return policies, auditPolicies, compiledRules, hasAuditRules, nil
}

// Account type tag keys and their recognised values. The tags are written by the
// browser extension / ingestion path onto the collection, never by this service.
const (
	tagKeyLoginUserEmailType = "login-user-email-type"
	tagKeyBrowserLLMAccount  = "browser-llm-account-type" // browser extension only
	tagKeyBrowserUserEmail   = "browser-user-email"       // browser extension only

	accountTypePersonal   = "personal"
	accountTypeEnterprise = "enterprise"
	accountTypeUnknown    = "unknown"
)

// accountTypeTagKeys lists the tag keys that carry an account type, in strict
// precedence order. login-user-email-type is the authoritative signal;
// browser-llm-account-type covers browser-extension collections that lack it.
//
// Deliberately NOT included: ai-agent-account-type. That tag carries the CLI's
// subscription plan tier (go, plus, pro, team, ...), which describes billing, not
// account ownership, and must not drive the personal-account guardrail.
var accountTypeTagKeys = []string{
	tagKeyLoginUserEmailType,
	tagKeyBrowserLLMAccount,
}

// blockPersonalAccountPolicyName returns the name of the first policy that has
// BlockPersonalAccounts enabled, or ("", false) if none.
func blockPersonalAccountPolicyName(policies []types.Policy) (string, bool) {
	for _, p := range policies {
		if p.BlockPersonalAccounts {
			return p.Info.Name, true
		}
	}
	return "", false
}

// refreshCollectionTagsIfNeeded fetches all collections from the database abstractor and
// rebuilds the in-memory map of vxlan_id → tag key → tag value.
func (s *Service) refreshCollectionTagsIfNeeded() {
	refreshInterval := time.Duration(s.config.CollectionRefreshIntervalMin) * time.Minute

	s.collectionTagsCache.mu.RLock()
	fresh := !s.collectionTagsCache.lastFetched.IsZero() && time.Since(s.collectionTagsCache.lastFetched) < refreshInterval
	s.collectionTagsCache.mu.RUnlock()
	if fresh {
		return
	}

	s.collectionTagsCache.mu.Lock()
	defer s.collectionTagsCache.mu.Unlock()

	// Double-check after acquiring write lock
	if !s.collectionTagsCache.lastFetched.IsZero() && time.Since(s.collectionTagsCache.lastFetched) < refreshInterval {
		return
	}

	raw, err := s.dbClient.FetchApiCollections()
	if err != nil {
		s.logger.Warn("Failed to fetch API collections for tag cache", zap.Error(err))
		s.collectionTagsCache.lastFetched = time.Now()
		return
	}

	var response struct {
		ApiCollections []struct {
			HostName string          `json:"hostName"`
			TagsList []collectionTag `json:"tagsList"`
		} `json:"apiCollections"`
	}
	if err := json.Unmarshal(raw, &response); err != nil {
		s.logger.Warn("Failed to parse API collections response", zap.Error(err))
		s.collectionTagsCache.lastFetched = time.Now()
		return
	}

	byHostName := make(map[string]map[string]string, len(response.ApiCollections))
	for _, c := range response.ApiCollections {
		if c.HostName == "" {
			continue
		}
		tags := make(map[string]string, len(c.TagsList))
		for _, t := range c.TagsList {
			if t.KeyName != "" {
				tags[t.KeyName] = t.Value
			}
		}
		byHostName[c.HostName] = tags
	}

	s.collectionTagsCache.byHostName = byHostName
	s.collectionTagsCache.lastFetched = time.Now()
	s.logger.Info("Collection tag cache refreshed", zap.Int("collectionsCount", len(byHostName)))
}

// getLoginUserEmailType looks up the host from request headers in the collection tag
// cache and resolves the account type from any of accountTypeTagKeys (see
// resolveAccountType). The account type is resolved ONLY from the collection's tags;
// if the host is not found in the collection cache, it returns "" (no fallback to the
// request tag).
func (s *Service) getLoginUserEmailType(reqHeaders map[string]string) string {
	host := extractHostHeader(reqHeaders)
	s.logger.Info("getLoginUserEmailType - host extracted", zap.String("host", host))
	if host == "" {
		return ""
	}

	s.collectionTagsCache.mu.RLock()
	tags, ok := s.collectionTagsCache.byHostName[host]
	cacheSize := len(s.collectionTagsCache.byHostName)
	s.collectionTagsCache.mu.RUnlock()

	s.logger.Info("getLoginUserEmailType - cache lookup",
		zap.String("host", host),
		zap.Bool("found", ok),
		zap.Int("cacheSize", cacheSize),
		zap.Any("tags", tags))

	if !ok {
		// Host has no matching collection — do not fall back to the request tag.
		s.logger.Info("getLoginUserEmailType - collection not found, returning empty", zap.String("host", host))
		return ""
	}

	accountType, srcKey := resolveAccountType(tags)
	s.logger.Info("getLoginUserEmailType - resolved account type",
		zap.String("value", accountType),
		zap.String("sourceTagKey", srcKey))
	return accountType
}

// resolveAccountType reads the account type from a collection's tags, returning the
// first non-empty value in accountTypeTagKeys order along with the key it came from
// (for logging). login-user-email-type is authoritative; browser-llm-account-type is
// consulted only when it is absent, for browser-extension collections.
//
// Strict precedence is deliberate: an authoritative "enterprise" is never overridden
// by a lower-precedence key, so this cannot block a request that the previous
// first-non-empty-wins behaviour allowed.
func resolveAccountType(tags map[string]string) (string, string) {
	for _, key := range accountTypeTagKeys {
		if v := normalizeAccountType(tags[key]); v != "" {
			return v, key
		}
	}
	return "", ""
}

// normalizeAccountType trims and lower-cases a raw tag value so comparisons against
// the accountType* constants are exact. Unrecognised values are returned as-is; the
// caller decides what to do with them (see the explicit match in ValidateRequest).
func normalizeAccountType(raw string) string {
	return strings.ToLower(strings.TrimSpace(raw))
}

// resolvePersonalAccountBlock decides whether a request must be blocked by the
// personal-account guardrail, for both ValidateRequest and ValidateBatch. It uses the
// same requestAccountType as the personal-accounts-only filter, so both always agree.
func (s *Service) resolvePersonalAccountBlock(policies []types.Policy, tag, fullRequest, path, sessionID string) (string, bool) {
	policyName, ok := blockPersonalAccountPolicyName(policies)
	if !ok {
		return "", false
	}

	accountType, source, domain, browser := s.requestAccountType(tag, fullRequest)
	fields := []zap.Field{
		zap.String("path", path),
		zap.String("sessionID", sessionID),
		zap.Bool("browser", browser),
		zap.String("accountType", accountType),
		zap.String("accountTypeSource", source),
		zap.String("emailDomain", domain),
		zap.Bool("orgDomainsConfigured", len(s.orgDomains()) > 0),
		zap.String("policyName", policyName),
	}
	if accountType == accountTypePersonal {
		s.logger.Warn("[ACCOUNT_TYPE] Block personal accounts - decision", append(fields, zap.String("decision", "block"))...)
		return policyName, true
	}
	s.logger.Info("[ACCOUNT_TYPE] Block personal accounts - decision", append(fields, zap.String("decision", "allow"))...)
	return "", false
}

// personalAccountReason returns the user-facing reason for a personal-account guardrail
// hit, worded to match the policy behaviour so an "alert" outcome is not reported as
// "Blocked". Any other behaviour falls back to the block wording.
func personalAccountReason(behaviour string) string {
	if strings.ToLower(strings.TrimSpace(behaviour)) == "alert" {
		return "Alert: personal accounts are not permitted by guardrail policy"
	}
	return "Blocked: personal accounts are not permitted by guardrail policy"
}

// reportPersonalAccountThreat asynchronously reports a personal-account block to the
// dashboard threat feed. Shared by the single-request and batch/ingest paths so both
// report identically. It is a no-op when skipThreat is set.
func (s *Service) reportPersonalAccountThreat(payloadToValidate string, reqHeaders map[string]string, ip, path, method, statusCodeStr, contextSource, host, sessionID, policyName, behaviour, severity, blockReason string, skipThreat bool) {
	if skipThreat {
		return
	}
	statusCode := 0
	if statusCodeStr != "" {
		fmt.Sscanf(statusCodeStr, "%d", &statusCode)
	}
	go func() {
		if err := mcp.ReportThreat(
			context.Background(),
			payloadToValidate,
			"",
			types.ThreatMetadata{
				PolicyName:   policyName,
				RuleViolated: "BlockPersonalAccounts",
				Severity:     severity,
				Reason:       blockReason,
			},
			ip,
			path,
			method,
			reqHeaders,
			nil,
			statusCode,
			types.ContextSource(contextSource),
			host,
			sessionID,
			behaviour,
			"",
		); err != nil {
			s.logger.Warn("Failed to report threat for personal account block", zap.String("policyName", policyName), zap.Error(err))
		}
	}()
}

// TODO: move reportAndBlockPersonalAccount to mcp library so threat reporting
// and validation live in one place alongside other policy enforcement.
func (s *Service) reportAndBlockPersonalAccount(_ context.Context, params *models.ValidateRequestParams, payloadToValidate, sessionID, requestID, policyName, behaviour, severity string) *mcp.ValidationResult {
	blockReason := personalAccountReason(behaviour)

	if s.sessionMgr != nil && sessionID != "" {
		s.sessionMgr.TrackResponse(sessionID, requestID, blockReason, true)
		s.sessionMgr.UpdateBlockedReason(sessionID, blockReason)
	}

	reqHeaders := make(map[string]string)
	if params.RequestHeaders != "" {
		json.Unmarshal([]byte(params.RequestHeaders), &reqHeaders)
	}
	s.reportPersonalAccountThreat(payloadToValidate, reqHeaders, params.IP, params.Path, params.Method,
		params.StatusCode, params.ContextSource, extractHostHeader(reqHeaders), sessionID, policyName, behaviour, severity, blockReason, params.EffectiveSkipThreat())

	return &mcp.ValidationResult{
		Allowed:   false,
		Reason:    blockReason,
		Behaviour: behaviour,
		Metadata: types.ThreatMetadata{
			PolicyName:   policyName,
			RuleViolated: "BlockPersonalAccounts",
			Severity:     severity,
			Reason:       blockReason,
		},
	}
}

// publicSharePolicyName returns the first policy name with BlockPublicShare enabled.
func publicSharePolicyName(policies []types.Policy) (string, bool) {
	for _, p := range policies {
		if p.BlockPublicShare {
			return p.Info.Name, true
		}
	}
	return "", false
}

// isVisibilityPublic matches claude.ai's chat-share body shape: {"visibility":"public"}.
func isVisibilityPublic(payload string) bool {
	var body struct {
		Visibility string `json:"visibility"`
	}
	return json.Unmarshal([]byte(payload), &body) == nil && body.Visibility == "public"
}

// isReadModePublic matches claude.ai's artifact-permission body shape: {"read":{"mode":"public"}}.
func isReadModePublic(payload string) bool {
	var body struct {
		Read struct {
			Mode string `json:"mode"`
		} `json:"read"`
	}
	return json.Unmarshal([]byte(payload), &body) == nil && body.Read.Mode == "public"
}

// shareEndpoint is one app's share/permission-change endpoint; add a row per new app.
// No host field: ENDPOINT traffic carries a synthetic device host, not a real one, so path+method match instead.
type shareEndpoint struct {
	app      string
	method   string
	path     *regexp.Regexp
	isPublic func(payload string) bool
	evidence *regexp.Regexp // the field that names the share public, for the Evidence column
}

// shareEndpoints — confirmed against real HAR captures of claude.ai's share flows.
var shareEndpoints = []shareEndpoint{
	{"claude", "POST", regexp.MustCompile(`/chat_conversations/[0-9a-fA-F-]{36}/share$`), isVisibilityPublic, regexp.MustCompile(`"visibility"\s*:\s*"public"`)},
	{"claude", "PATCH", regexp.MustCompile(`/api/frame/perm/[0-9a-fA-F-]{36}$`), isReadModePublic, regexp.MustCompile(`"mode"\s*:\s*"public"`)},
}

// matchShareEndpoint finds the shareEndpoints row for this path+method, or nil.
func matchShareEndpoint(path, method string) *shareEndpoint {
	path = strings.SplitN(path, "?", 2)[0]
	for i := range shareEndpoints {
		if shareEndpoints[i].method == method && shareEndpoints[i].path.MatchString(path) {
			return &shareEndpoints[i]
		}
	}
	return nil
}

// publicShareVerdict returns the matched app name and whether its body is public.
func publicShareVerdict(path, method, payload string) (string, bool) {
	e := matchShareEndpoint(path, method)
	if e == nil {
		return "", false
	}
	return e.app, e.isPublic(payload)
}

// publicShareEvidence locates the "public" field so the Evidence column shows it, not "-".
func publicShareEvidence(path, method, payload string) []types.SchemaError {
	e := matchShareEndpoint(path, method)
	if e == nil {
		return nil
	}
	loc := e.evidence.FindStringIndex(payload)
	if loc == nil {
		return nil
	}
	return []types.SchemaError{{
		Start: loc[0], End: loc[1], Phrase: payload[loc[0]:loc[1]],
		Message: "Public sharing of chat/artifact", Location: "LOCATION_BODY",
	}}
}

// resolvePublicShareBlock returns the offending policy name when a public share is blocked.
func (s *Service) resolvePublicShareBlock(policies []types.Policy, path, method, payload, sessionID string) (string, bool) {
	policyName, ok := publicSharePolicyName(policies)
	if !ok {
		return "", false
	}
	app, blocked := publicShareVerdict(path, method, payload)
	if !blocked {
		return "", false
	}
	s.logger.Warn("resolvePublicShareBlock - blocking public share",
		zap.String("app", app),
		zap.String("path", path),
		zap.String("method", method),
		zap.String("policyName", policyName),
		zap.String("sessionID", sessionID))
	return policyName, true
}

// publicShareReason mirrors personalAccountReason's alert/block wording split.
func publicShareReason(behaviour string) string {
	if strings.ToLower(strings.TrimSpace(behaviour)) == "alert" {
		return "Alert: public sharing of chats/artifacts is not permitted by guardrail policy"
	}
	return "Blocked: public sharing of chats/artifacts is not permitted by guardrail policy"
}

// reportPublicShareThreat mirrors reportPersonalAccountThreat; no-op when skipThreat is set.
func (s *Service) reportPublicShareThreat(payloadToValidate string, reqHeaders map[string]string, ip, path, method, statusCodeStr, contextSource, host, sessionID, policyName, behaviour, severity, blockReason string, skipThreat bool) {
	if skipThreat {
		return
	}
	statusCode := 0
	if statusCodeStr != "" {
		fmt.Sscanf(statusCodeStr, "%d", &statusCode)
	}
	go func() {
		if err := mcp.ReportThreat(
			context.Background(),
			payloadToValidate,
			"",
			types.ThreatMetadata{
				PolicyName:   policyName,
				RuleViolated: "BlockPublicShare",
				Severity:     severity,
				Reason:       blockReason,
				SchemaErrors: publicShareEvidence(path, method, payloadToValidate),
			},
			ip,
			path,
			method,
			reqHeaders,
			nil,
			statusCode,
			types.ContextSource(contextSource),
			host,
			sessionID,
			behaviour,
			"",
		); err != nil {
			s.logger.Warn("Failed to report threat for public share block", zap.String("policyName", policyName), zap.Error(err))
		}
	}()
}

// reportAndBlockPublicShare mirrors reportAndBlockPersonalAccount.
func (s *Service) reportAndBlockPublicShare(params *models.ValidateRequestParams, payloadToValidate, sessionID, requestID, policyName, behaviour, severity string) *mcp.ValidationResult {
	blockReason := publicShareReason(behaviour)

	if s.sessionMgr != nil && sessionID != "" {
		s.sessionMgr.TrackResponse(sessionID, requestID, blockReason, true)
		s.sessionMgr.UpdateBlockedReason(sessionID, blockReason)
	}

	reqHeaders := make(map[string]string)
	if params.RequestHeaders != "" {
		json.Unmarshal([]byte(params.RequestHeaders), &reqHeaders)
	}
	s.reportPublicShareThreat(payloadToValidate, reqHeaders, params.IP, params.Path, params.Method,
		params.StatusCode, params.ContextSource, extractHostHeader(reqHeaders), sessionID, policyName, behaviour, severity, blockReason, params.EffectiveSkipThreat())

	return &mcp.ValidationResult{
		Allowed:   false,
		Reason:    blockReason,
		Behaviour: behaviour,
		Metadata: types.ThreatMetadata{
			PolicyName:   policyName,
			RuleViolated: "BlockPublicShare",
			Severity:     severity,
			Reason:       blockReason,
		},
	}
}

func isAlertBehaviour(behaviour string) bool {
	return mcp.ParseBehaviour(behaviour) == mcp.BehaviourAlert
}

// partitionAlertPolicies separates the alert-behaviour policies, whose guard-check hits are
// reported but never enforced, from the ones that can stop the request.
func partitionAlertPolicies(policies []types.Policy) (enforcing, alerting []types.Policy) {
	for _, p := range policies {
		if isAlertBehaviour(p.Behaviour) {
			alerting = append(alerting, p)
		} else {
			enforcing = append(enforcing, p)
		}
	}
	return enforcing, alerting
}

// guardReport carries what a guard-check threat report needs, from either validate path.
type guardReport struct {
	payload, ip, path, method, statusCode, contextSource, host, sessionID string
	headers                                                               map[string]string
	skipThreat                                                            bool
}

// reportAlertGuardChecks runs the personal-account and public-share guard checks for alert
// policies: a hit is reported to threat activity and the request carries on.
func (s *Service) reportAlertGuardChecks(alerting []types.Policy, tag, fullRequest string, r guardReport) {
	if len(alerting) == 0 {
		return
	}
	alert := string(mcp.BehaviourAlert)
	if name, hit := s.resolvePersonalAccountBlock(alerting, tag, fullRequest, r.path, r.sessionID); hit {
		s.reportPersonalAccountThreat(r.payload, r.headers, r.ip, r.path, r.method, r.statusCode, r.contextSource, r.host,
			r.sessionID, name, alert, severityForPolicy(alerting, name), personalAccountReason(alert), r.skipThreat)
	}
	if name, hit := s.resolvePublicShareBlock(alerting, r.path, r.method, r.payload, r.sessionID); hit {
		s.reportPublicShareThreat(r.payload, r.headers, r.ip, r.path, r.method, r.statusCode, r.contextSource, r.host,
			r.sessionID, name, alert, severityForPolicy(alerting, name), publicShareReason(alert), r.skipThreat)
	}
}

// checkBlockedHost evaluates the request against cached blocked-host rules via the mcp library.
// Returns a block ValidationResult on a match, or nil to allow.
func (s *Service) checkBlockedHost(params *models.ValidateRequestParams, valCtx *mcp.ValidationContext, payloadToValidate, sessionID, requestID string, policies []types.Policy) *mcp.ValidationResult {
	policyName, matchedPattern, ok := s.matchBlockedHost(params, valCtx, policies)
	if !ok {
		return nil
	}
	s.logger.Warn("ValidateRequest - blocking request via blocked-host policy",
		zap.String("path", params.Path),
		zap.String("method", params.Method),
		zap.String("host", extractHostHeader(valCtx.RequestHeaders)),
		zap.String("pattern", matchedPattern),
		zap.String("policy", policyName),
		zap.String("sessionID", sessionID),
		zap.String("requestID", requestID))
	return s.reportAndBlockHost(params, valCtx, payloadToValidate, sessionID, requestID, policyName, matchedPattern, behaviourForPolicy(policies, policyName))
}

// matchBlockedHost returns the policy and pattern of the first blocked-host rule, among the
// given policies, that the request matches.
func (s *Service) matchBlockedHost(params *models.ValidateRequestParams, valCtx *mcp.ValidationContext, policies []types.Policy) (policyName, matchedPattern string, ok bool) {
	s.cache.mu.RLock()
	allRules := s.cache.blockedHosts
	s.cache.mu.RUnlock()
	if len(allRules) == 0 {
		return "", "", false
	}

	// Narrow to rules from policies applicable to this server.
	activePolicyNames := make(map[string]struct{}, len(policies))
	for _, p := range policies {
		activePolicyNames[p.Info.Name] = struct{}{}
	}
	var scoped []mcp.BlockedHostRule
	for _, r := range allRules {
		if _, ok := activePolicyNames[r.PolicyName]; ok {
			scoped = append(scoped, r)
		}
	}
	if len(scoped) == 0 {
		return "", "", false
	}

	reqHost := extractHostHeader(valCtx.RequestHeaders)
	s.logger.Info("[BLOCKED_HOST] running blocked-host check",
		zap.String("feature", "blocked-host-v1"),
		zap.String("host", reqHost),
		zap.String("path", params.Path),
		zap.String("contextSource", params.ContextSource),
		zap.Int("ruleCount", len(scoped)),
		zap.Strings("patterns", mcp.BlockedHostPatterns(scoped)))

	return mcp.CheckBlockedHosts(valCtx.Tag, reqHost, params.Path, params.ContextSource, scoped)
}

// behaviourForPolicy returns the configured behaviour (lowercased) for the named policy,
// defaulting to "block" when the policy is missing or has no behaviour set. Mirrors the
// mcp library's effectiveViolationBehaviour so the guardrails-service's own reporters send
// the policy's behaviour (e.g. "approval") instead of a hardcoded "block".
func behaviourForPolicy(policies []types.Policy, policyName string) string {
	for _, p := range policies {
		if p.Info.Name == policyName {
			if b := strings.TrimSpace(p.Behaviour); b != "" {
				return strings.ToLower(b)
			}
			break
		}
	}
	return "block"
}

// severityForPolicy returns the named policy's configured severity, defaulting to "MEDIUM".
func severityForPolicy(policies []types.Policy, policyName string) string {
	for _, p := range policies {
		if p.Info.Name == policyName {
			if sev := strings.TrimSpace(p.Severity); sev != "" {
				return strings.ToUpper(sev)
			}
			break
		}
	}
	return "MEDIUM"
}

func (s *Service) reportAndBlockHost(params *models.ValidateRequestParams, valCtx *mcp.ValidationContext, payloadToValidate, sessionID, requestID, policyName, matchedPattern, behaviour string) *mcp.ValidationResult {
	return s.reportAndBlock(params, valCtx, payloadToValidate, sessionID, requestID, blockedHostMetadata(policyName, matchedPattern, behaviour), behaviour)
}

// blockedHostMetadata is worded to match the behaviour, like personalAccountReason.
func blockedHostMetadata(policyName, matchedPattern, behaviour string) types.ThreatMetadata {
	verb := "Request blocked"
	if isAlertBehaviour(behaviour) {
		verb = "Request alerted"
	}
	reason := verb + " by guardrail policy (blocked host pattern: " + matchedPattern + ")"
	return types.ThreatMetadata{
		PolicyName:   policyName,
		RuleViolated: "BlockedHost",
		Severity:     "HIGH",
		Reason:       reason,
	}
}

// reportAndBlock tracks the block on the session, reports the threat and returns a block result.
func (s *Service) reportAndBlock(params *models.ValidateRequestParams, valCtx *mcp.ValidationContext, payloadToValidate, sessionID, requestID string, metadata types.ThreatMetadata, behaviour string) *mcp.ValidationResult {
	reason := metadata.Reason
	if s.sessionMgr != nil && sessionID != "" {
		s.sessionMgr.TrackResponse(sessionID, requestID, reason, true)
		s.sessionMgr.UpdateBlockedReason(sessionID, reason)
	}
	s.reportGuardThreat(params, valCtx, payloadToValidate, sessionID, metadata, behaviour)

	return &mcp.ValidationResult{
		Allowed:         false,
		Modified:        false,
		ModifiedPayload: payloadToValidate,
		Reason:          reason,
		Metadata:        metadata,
		Behaviour:       behaviour,
	}
}

// reportGuardThreat reports a guard-check hit to threat activity, without enforcing it.
func (s *Service) reportGuardThreat(params *models.ValidateRequestParams, valCtx *mcp.ValidationContext, payloadToValidate, sessionID string, metadata types.ThreatMetadata, behaviour string) {
	if !params.EffectiveSkipThreat() {
		go func() {
			if err := mcp.ReportThreat(
				context.Background(),
				payloadToValidate,
				"",
				metadata,
				params.IP,
				params.Path,
				params.Method,
				valCtx.RequestHeaders,
				nil,
				valCtx.StatusCode,
				types.ContextSource(params.ContextSource),
				extractHostHeader(valCtx.RequestHeaders),
				sessionID,
				behaviour,
				"",
			); err != nil {
				s.logger.Warn("Failed to report threat for blocked host", zap.Error(err))
			}
		}()
	}
}

// extractHostHeader extracts the host header value from request headers
// isToolCallPath returns true if the path corresponds to a tool call
// rather than a user prompt or other request type.
// MCP tools: /mcp, non-MCP tools: /tool/<name>, GitHub Copilot: /copilot/tool/<name>
func isToolCallPath(path string) bool {
	return strings.HasPrefix(path, "/mcp") ||
		strings.HasPrefix(path, "/tool") ||
		strings.Contains(path, "/tool/")
}

// isErrorStatusCode returns true if the status code string represents an HTTP error (4xx/5xx).
func isErrorStatusCode(statusCode string) bool {
	if len(statusCode) == 3 && (statusCode[0] == '4' || statusCode[0] == '5') {
		return true
	}
	return false
}

func extractHostHeader(headers map[string]string) string {
	if host, ok := headers["Host"]; ok {
		return host
	}
	if host, ok := headers["host"]; ok {
		return host
	}
	return ""
}

// hostFromRequestHeaders parses the raw request-headers JSON and returns the
// Host header value (empty if absent or unparseable).
func hostFromRequestHeaders(rawHeaders string) string {
	if rawHeaders == "" {
		return ""
	}
	headers := make(map[string]string)
	if err := json.Unmarshal([]byte(rawHeaders), &headers); err != nil {
		return ""
	}
	return extractHostHeader(headers)
}

// checkToolCallAnomaly records a tool call for each filtered policy that has
// anomaly detection enabled. Only fires for agentic tool-call paths.
// Returns a block result if any policy with behaviour "block" triggers an anomaly.
func (s *Service) checkToolCallAnomaly(ctx context.Context, params *models.ValidateRequestParams, sessionID string, policies []types.Policy, contextSource string) *mcp.ValidationResult {
	if !isToolCallPath(params.Path) {
		s.logger.Info("checkToolCallAnomaly skipped - not a tool call path",
			zap.String("path", params.Path),
			zap.String("sessionID", sessionID),
			zap.String("contextSource", contextSource))
		return nil
	}
	s.cache.mu.RLock()
	anomalyMap := s.cache.anomalyByPolicy
	s.cache.mu.RUnlock()
	s.logger.Info("checkToolCallAnomaly entered evaluation",
		zap.String("path", params.Path),
		zap.String("sessionID", sessionID),
		zap.String("contextSource", contextSource),
		zap.Int("anomalyMapSize", len(anomalyMap)),
		zap.Int("policiesCount", len(policies)),
		zap.Strings("policyNames", policyNames(policies)))
	if len(anomalyMap) == 0 {
		s.logger.Info("checkToolCallAnomaly skipped - anomaly map empty",
			zap.String("path", params.Path),
			zap.String("sessionID", sessionID))
		return nil
	}
	for _, p := range policies {
		cfg, ok := anomalyMap[p.Info.Name]
		s.logger.Info("checkToolCallAnomaly policies loop call - ",
			zap.String("policyName", p.Info.Name),
			zap.Bool("isFound", ok))

		if !ok {
			continue
		}
		event, breached := s.anomalyDetector.RecordToolCall(ctx, sessionID, cfg.PolicyName, cfg.ToolCallLimit)
		s.logger.Info("checkToolCallAnomaly recorded tool call",
			zap.String("policyName", cfg.PolicyName),
			zap.String("sessionID", sessionID),
			zap.Int("toolCallLimit", cfg.ToolCallLimit),
			zap.Bool("breached", breached),
			zap.Bool("firstFire", event != nil))
		if breached {
			details := fmt.Sprintf("Tool call limit exceeded: %d calls per session (policy: %s)", cfg.ToolCallLimit, cfg.PolicyName)
			s.logger.Warn("Anomaly detected: tool call limit exceeded",
				zap.String("sessionID", sessionID),
				zap.String("policy", cfg.PolicyName),
				zap.String("behaviour", cfg.Behaviour),
				zap.Bool("firstFire", event != nil),
				zap.String("path", params.Path))
			if event != nil {
				go session.ReportAnomaly(event, params, cfg.PolicyName, cfg.Behaviour, p.Severity, s.logger)
			}
			if cfg.Behaviour == "block" {
				return &mcp.ValidationResult{
					Allowed:   false,
					Reason:    details,
					Behaviour: "block",
					Metadata: types.ThreatMetadata{
						PolicyName:   cfg.PolicyName,
						RuleViolated: session.AnomalyTypeToolCallRate,
						Severity:     p.Severity,
						Reason:       details,
					},
				}
			}
		}
	}
	return nil
}

// checkErrorAnomaly records an error for each filtered policy that
// has anomaly detection enabled. Only fires for agentic tool-call paths with 4xx/5xx.
// Returns a block result if any policy with behaviour "block" triggers an anomaly.
func (s *Service) checkErrorAnomaly(ctx context.Context, params *models.ValidateRequestParams, sessionID string, policies []types.Policy, contextSource string) *mcp.ValidationResult {
	if !isToolCallPath(params.Path) || !isErrorStatusCode(params.StatusCode) {
		s.logger.Info("checkErrorAnomaly skipped - not a tool call path or not an error status",
			zap.String("path", params.Path),
			zap.String("statusCode", params.StatusCode),
			zap.Bool("isToolCallPath", isToolCallPath(params.Path)),
			zap.Bool("isErrorStatusCode", isErrorStatusCode(params.StatusCode)),
			zap.String("sessionID", sessionID),
			zap.String("contextSource", contextSource))
		return nil
	}
	s.cache.mu.RLock()
	anomalyMap := s.cache.anomalyByPolicy
	s.cache.mu.RUnlock()
	s.logger.Info("checkErrorAnomaly entered evaluation",
		zap.String("path", params.Path),
		zap.String("statusCode", params.StatusCode),
		zap.String("sessionID", sessionID),
		zap.String("contextSource", contextSource),
		zap.Int("anomalyMapSize", len(anomalyMap)),
		zap.Int("policiesCount", len(policies)),
		zap.Strings("policyNames", policyNames(policies)))
	if len(anomalyMap) == 0 {
		s.logger.Info("checkErrorAnomaly skipped - anomaly map empty",
			zap.String("path", params.Path),
			zap.String("sessionID", sessionID))
		return nil
	}
	for _, p := range policies {
		cfg, ok := anomalyMap[p.Info.Name]
		s.logger.Info("checkErrorAnomaly policies loop call - ",
			zap.String("policyName", p.Info.Name),
			zap.Bool("isFound", ok))

		if !ok {
			continue
		}
		event, breached := s.anomalyDetector.RecordError(ctx, sessionID, cfg.PolicyName, cfg.ErrorLimit)
		s.logger.Info("checkErrorAnomaly recorded error",
			zap.String("policyName", cfg.PolicyName),
			zap.String("sessionID", sessionID),
			zap.Int("errorLimit", cfg.ErrorLimit),
			zap.Bool("breached", breached),
			zap.Bool("firstFire", event != nil))
		if breached {
			details := fmt.Sprintf("Error limit exceeded: %d errors per session (policy: %s)", cfg.ErrorLimit, cfg.PolicyName)
			s.logger.Warn("Anomaly detected: error limit exceeded",
				zap.String("sessionID", sessionID),
				zap.String("policy", cfg.PolicyName),
				zap.String("behaviour", cfg.Behaviour),
				zap.Bool("firstFire", event != nil),
				zap.String("path", params.Path),
				zap.String("statusCode", params.StatusCode))
			if event != nil {
				go session.ReportAnomaly(event, params, cfg.PolicyName, cfg.Behaviour, p.Severity, s.logger)
			}
			if cfg.Behaviour == "block" {
				return &mcp.ValidationResult{
					Allowed:   false,
					Reason:    details,
					Behaviour: "block",
					Metadata: types.ThreatMetadata{
						PolicyName:   cfg.PolicyName,
						RuleViolated: session.AnomalyTypeErrorRate,
						Severity:     p.Severity,
						Reason:       details,
					},
				}
			}
		}
	}
	return nil
}

// fetchAndParsePolicies fetches policies from database abstractor and parses them
func (s *Service) fetchAndParsePolicies() ([]types.Policy, map[string]*types.AuditPolicy, map[string]*regexp.Regexp, bool, []mcp.BlockedHostRule, map[string]*ignorePhraseMatcher, map[string]*anomalyCfg, auditDecisions, error) {
	var rawGuardrailPolicies, rawAuditPolicies []byte

	g := new(errgroup.Group)
	g.Go(func() error {
		var err error
		rawGuardrailPolicies, err = s.dbClient.FetchGuardrailPolicies()
		if err != nil {
			return fmt.Errorf("failed to fetch guardrail policies: %w", err)
		}
		return nil
	})
	g.Go(func() error {
		var err error
		rawAuditPolicies, err = s.dbClient.FetchMcpAuditInfo()
		if err != nil {
			s.logger.Warn("Failed to fetch MCP audit info", zap.Error(err))
			rawAuditPolicies = []byte("{}")
		}
		return nil
	})
	if err := g.Wait(); err != nil {
		return nil, nil, nil, false, nil, nil, nil, auditDecisions{}, err
	}

	// Parse the wrapper object containing guardrailPolicies array
	var response struct {
		GuardrailPolicies []mcp.GuardrailsPolicy `json:"guardrailPolicies"`
	}
	if err := json.Unmarshal(rawGuardrailPolicies, &response); err != nil {
		s.logger.Error("Failed to parse guardrail policies",
			zap.Error(err),
			zap.Int("size", len(rawGuardrailPolicies)),
			zap.String("rawResponsePreview", string(rawGuardrailPolicies[:min(len(rawGuardrailPolicies), 500)])))
		return nil, nil, nil, false, nil, nil, nil, auditDecisions{}, fmt.Errorf("failed to parse guardrail policies: %w", err)
	}

	s.logger.Info("Parsed guardrail policies",
		zap.Int("count", len(response.GuardrailPolicies)))

	// Convert GuardrailsPolicy to Policy using library function
	var policies []types.Policy
	for _, gp := range response.GuardrailPolicies {
		if gp.Active { // Only include active policies
			policy := mcp.ConvertGuardrailsToPolicy(&gp)
			policies = append(policies, policy)
		}
	}

	// [GUARDRAIL_FLOW] 1/3 — fetched & parsed active policies from cyborg.
	for _, p := range policies {
		s.logger.Info("[GUARDRAIL_FLOW] fetched policy",
			zap.String("name", p.Info.Name),
			zap.String("behaviour", p.Behaviour),
			zap.Bool("applyToAllServers", p.ApplyToAllServers),
			zap.Int("approvedServersCount", len(p.ApprovedServers)))
	}

	// Build per-policy anomaly config map so validate-time checks respect scoping.
	anomalyMap := make(map[string]*anomalyCfg)
	for _, gp := range response.GuardrailPolicies {
		s.logger.Info("checking anomaly config in policy",
			zap.String("policyName", gp.Name),
			zap.Bool("active", gp.Active),
			zap.Bool("hasAnomalyConfig", gp.AnomalyDetection != nil),
			zap.Bool("anomalyEnabled", gp.AnomalyDetection != nil && gp.AnomalyDetection.Enabled))
		if gp.Active && gp.AnomalyDetection != nil && gp.AnomalyDetection.Enabled {
			ad := gp.AnomalyDetection
			anomalyMap[gp.Name] = &anomalyCfg{
				ToolCallLimit: ad.ToolCallLimit,
				ErrorLimit:    ad.ErrorLimit,
				PolicyName:    gp.Name,
				Behaviour:     gp.Behaviour,
			}
			s.logger.Info("anomaly config added to map",
				zap.String("policyName", gp.Name),
				zap.String("behaviour", gp.Behaviour),
				zap.Int("toolCallLimit", ad.ToolCallLimit),
				zap.Int("errorLimit", ad.ErrorLimit))
		}
	}
	s.logger.Info("anomaly config map built",
		zap.Int("anomalyMapSize", len(anomalyMap)),
		zap.Int("totalPoliciesFetched", len(response.GuardrailPolicies)))

	// Compile blocked-host rules from the converted policies (uses policy.BlockedHosts patterns).
	blockedHostRules := mcp.CompileBlockedHostRules(policies)
	s.logger.Info("[BLOCKED_HOST] compiled blocked-host rules from policies",
		zap.String("feature", "blocked-host-v1"),
		zap.Int("ruleCount", len(blockedHostRules)),
		zap.Strings("patterns", mcp.BlockedHostPatterns(blockedHostRules)))

	// Parse the wrapper object containing mcpAuditInfoList array
	var auditResponse struct {
		McpAuditInfoList []*types.AuditPolicy `json:"mcpAuditInfoList"`
	}
	if err := json.Unmarshal(rawAuditPolicies, &auditResponse); err != nil {
		s.logger.Warn("Failed to parse MCP audit info",
			zap.Error(err),
			zap.Int("size", len(rawAuditPolicies)),
			zap.String("rawResponsePreview", string(rawAuditPolicies[:min(len(rawAuditPolicies), 500)])))
		auditResponse.McpAuditInfoList = []*types.AuditPolicy{}
	}

	// Convert array to map keyed by (resourceName, serverIdentity). Each
	// row is indexed under both its raw mcpHost and its device-stripped
	// form so a single probe at validation time matches both legacy
	// device-prefixed rows and already-canonical rows. See
	// mcp.IndexAuditPolicy for the rationale.
	auditPolicies := make(map[string]*types.AuditPolicy)
	for _, policy := range auditResponse.McpAuditInfoList {
		mcp.IndexAuditPolicy(auditPolicies, policy)
	}

	s.logger.Info("Parsed audit policies",
		zap.Int("count", len(auditPolicies)))

	// Compile regex rules from policies
	compiledRules := make(map[string]*regexp.Regexp)
	for _, policy := range policies {
		// Compile request payload rules
		for _, rule := range policy.Filters.RequestPayload {
			if rule.Type == "regex" && rule.Pattern != "" {
				if compiled, err := regexp.Compile(rule.Pattern); err == nil {
					compiledRules[rule.Pattern] = compiled
				} else {
					s.logger.Warn("Failed to compile regex pattern",
						zap.String("pattern", rule.Pattern),
						zap.Error(err))
				}
			}
		}
		// Compile response payload rules
		for _, rule := range policy.Filters.ResponsePayload {
			if rule.Type == "regex" && rule.Pattern != "" {
				if compiled, err := regexp.Compile(rule.Pattern); err == nil {
					compiledRules[rule.Pattern] = compiled
				} else {
					s.logger.Warn("Failed to compile regex pattern",
						zap.String("pattern", rule.Pattern),
						zap.Error(err))
				}
			}
		}
	}

	hasAuditRules := len(auditPolicies) > 0

	// Compile the ignore-phrase matchers once here (refresh time), not per request —
	// see compileIgnorePhraseMatchersByPolicy and groupPoliciesForIsolatedRedaction.
	ignorePhraseMatchersByPolicy := compileIgnorePhraseMatchersByPolicy(policies)

	s.logger.Info("Successfully fetched and parsed policies",
		zap.Int("guardrailPolicies", len(policies)),
		zap.Int("auditPolicies", len(auditPolicies)),
		zap.Int("compiledRules", len(compiledRules)),
		zap.Int("ignorePhrasePolicies", len(ignorePhraseMatchersByPolicy)))

	return policies, auditPolicies, compiledRules, hasAuditRules, blockedHostRules, ignorePhraseMatchersByPolicy, anomalyMap, rejectedAuditDecisions(rawAuditPolicies), nil
}

// validationContextFromParams builds mcp.ValidationContext from traffic params and explicit payload strings for the context.
// Callers pass requestPayloadForCtx / responsePayloadForCtx as the strings stored on the context (e.g. summary-injected request body for ProcessRequest).
func (s *Service) validationContextFromParams(
	params *models.ValidateRequestParams,
	sessionID string,
	requestPayloadForCtx string,
	responsePayloadForCtx string,
	logPrefix string,
	mcpAllowedHostList []types.McpAllowedList,
	compiledRules map[string]*regexp.Regexp,
) *mcp.ValidationContext {
	// Parse headers and status code
	reqHeaders := make(map[string]string)
	respHeaders := make(map[string]string)
	if params.RequestHeaders != "" {
		if err := json.Unmarshal([]byte(params.RequestHeaders), &reqHeaders); err != nil {
			s.logger.Warn(logPrefix+" - failed to parse request headers, proceeding with empty headers",
				zap.String("sessionID", sessionID),
				zap.Error(err))
		}
	}
	if params.ResponseHeaders != "" {
		if err := json.Unmarshal([]byte(params.ResponseHeaders), &respHeaders); err != nil {
			s.logger.Warn(logPrefix+" - failed to parse response headers, proceeding with empty headers",
				zap.String("sessionID", sessionID),
				zap.Error(err))
		}
	}

	statusCode := 0
	if params.StatusCode != "" {
		fmt.Sscanf(params.StatusCode, "%d", &statusCode)
	}

	// Extract host header for McpServerName
	mcpServerName := extractHostHeader(reqHeaders)
	contextSource := params.ContextSource

	return &mcp.ValidationContext{
		IP:                 params.IP,
		DestIP:             params.DestIP,
		Endpoint:           params.Path,
		Method:             params.Method,
		RequestHeaders:     reqHeaders,
		ResponseHeaders:    respHeaders,
		StatusCode:         statusCode,
		RequestPayload:     requestPayloadForCtx,
		ResponsePayload:    responsePayloadForCtx,
		ContextSource:      types.ContextSource(contextSource),
		McpServerName:      mcpServerName,
		SessionID:          sessionID,
		AktoAccountID:      params.AktoAccountID,
		SkipThreat:         params.EffectiveSkipThreat(), // Set skipThreat directly in context
		Tag:                params.Tag,
		AllowedLists:       mcpAllowedHostList,
		CompiledRegexRules: compiledRules,
		FullRequest:        params.FullRequest,
	}
}

func isMCPToolsCall(payload string) bool {
	var request struct {
		JSONRPC string `json:"jsonrpc"`
		Method  string `json:"method"`
	}
	if err := json.Unmarshal([]byte(payload), &request); err != nil {
		return false
	}
	return request.JSONRPC == "2.0" && request.Method == "tools/call"
}

// extractPayloadForValidation extracts configured JSON fields for guardrail evaluation.
// MCP tools/call keeps its complete protocol envelope so mcp-endpoint-shield can
// generically inspect params.arguments. Other traffic uses dashboard
// guardrailSchema → GUARDRAIL_FIELD_MAPPING env → raw payload.
func (s *Service) extractPayloadForValidation(payload, method, path string, isRequest bool) string {
	key := EndpointKey(method, path)

	if isRequest && isMCPToolsCall(payload) {
		s.logger.Debug("[SchemaExtract] preserving MCP tools/call for protocol-aware extraction",
			zap.String("endpoint", key))
		return payload
	}

	fields := resolveFieldsForEndpoint(method, path, isRequest)
	if len(fields) == 0 {
		s.logger.Debug("[SchemaExtract] no field mapping for endpoint, using raw payload",
			zap.String("endpoint", key),
			zap.Bool("isRequest", isRequest))
		return payload
	}

	source := "dashboard"
	if gs, ok := GlobalGuardrailSchemaRegistry().Get(key); !ok || gs == nil ||
		(isRequest && !gs.HasRequestFields()) || (!isRequest && !gs.HasResponseFields()) {
		source = "env"
	}

	s.logger.Info("[SchemaExtract] attempting field extraction",
		zap.String("endpoint", key),
		zap.Bool("isRequest", isRequest),
		zap.String("source", source),
		zap.Int("fieldCount", len(fields)))

	var extracted string
	if source == "env" {
		extracted = ExtractContentFirst(payload, fields)
	} else {
		extracted = ExtractContent(payload, fields)
	}
	if extracted == "" {
		s.logger.Warn("[SchemaExtract] schema present but no fields matched payload, falling back to raw payload",
			zap.String("endpoint", key),
			zap.Bool("isRequest", isRequest),
			zap.Int("fieldCount", len(fields)),
			zap.Int("payloadLength", len(payload)))
		return payload
	}

	finalPayload := extracted
	if !strings.HasPrefix(strings.TrimSpace(extracted), "{") {
		if b, err := json.Marshal(map[string]string{"text": extracted}); err == nil {
			finalPayload = string(b)
		}
	}

	s.logger.Info("[SchemaExtract] extraction successful",
		zap.String("endpoint", key),
		zap.Bool("isRequest", isRequest),
		zap.Int("fieldCount", len(fields)),
		zap.Int("extractedLength", len(extracted)),
		zap.Int("finalPayloadLength", len(finalPayload)))

	return finalPayload
}

// BackpressureSnapshot exposes the scan breaker's current state for diagnostics.
// The breaker lives in the mcp processor (remote-scanner boundary); guardrails-
// service just surfaces its snapshot on GET /backpressure.
func (s *Service) BackpressureSnapshot() mcp.ScanBackpressureSnapshot {
	return mcp.GetScanBackpressureSnapshot()
}

// withValidationDeadline caps scanning and any subsequent block-message
// localization. When disabled (<=0), the caller's context still applies.
func (s *Service) withValidationDeadline(ctx context.Context) (context.Context, context.CancelFunc) {
	if s.config == nil || s.config.ValidationTimeoutMs <= 0 {
		return ctx, func() {}
	}
	return context.WithTimeout(ctx, time.Duration(s.config.ValidationTimeoutMs)*time.Millisecond)
}

// passOutcome is one validation pass's result.
type passOutcome struct {
	result              *mcp.ProcessResult
	evalPayload         string
	preRedactionPayload string
	err                 error
	ran                 bool
	// fromSession is set when this is the session-summary pass's outcome.
	fromSession bool
}

// validateWithSessionPass runs the bare pass (single prompt, no session) and, when
// session guardrails are enabled, the session-summary pass concurrently. A blocking
// bare verdict wins without waiting on the session pass; otherwise the session
// verdict is used if a summary applied. sessionDrivenBlock reports whether the block
// came from the session pass.
//
// Each pass gets its own copy of valCtx since the processor writes to it; the winning
// copy is written back so callers see the same context state as the sequential flow.
//
// The session pass runs muted (SkipThreat) so a request the bare pass blocks is not
// reported twice; when the session verdict wins, reportSessionVerdict reports it.
func (s *Service) validateWithSessionPass(
	valCtx *mcp.ValidationContext,
	sessionID, barePayload string,
	summaryPayload func() (string, bool),
	validate func(vc *mcp.ValidationContext, payload string) (*mcp.ProcessResult, string, string, error),
) (out passOutcome, sessionDrivenBlock bool) {
	bareCtx := *valCtx
	bareCtx.SessionID = ""

	sessionEnabled := s.config != nil && s.config.SessionEnabled
	sessCtx := *valCtx
	sessCtx.SessionID = sessionID
	sessCtx.SkipThreat = true
	sessCtx.FirstPrompt = nil // the summary is not the user's prompt
	// Keeps request-side redaction results on ProcessResult.PendingThreatReports
	// instead of sending them, so a winning session pass can report them exactly.
	sessCtx.DeferRequestThreatReport = true
	// Buffered so the goroutine never blocks when a blocking bare verdict returns early.
	sessCh := make(chan passOutcome, 1)
	if sessionEnabled {
		go func() {
			defer func() {
				if p := recover(); p != nil {
					s.logger.Error("Session summary validation pass panicked",
						zap.String("sessionID", sessionID),
						zap.Any("panic", p))
					sessCh <- passOutcome{ran: true, fromSession: true, err: fmt.Errorf("session summary pass panicked: %v", p)}
				}
			}()
			withSummary, ok := summaryPayload()
			if !ok {
				sessCh <- passOutcome{}
				return
			}
			s.logger.Info("Session summary changed payload, running summary validation pass",
				zap.String("sessionID", sessionID))
			result, eval, pre, err := validate(&sessCtx, withSummary)
			sessCh <- passOutcome{result: result, evalPayload: eval, preRedactionPayload: pre, err: err, ran: true, fromSession: true}
		}()
	}

	result, eval, pre, err := validate(&bareCtx, barePayload)
	bare := passOutcome{result: result, evalPayload: eval, preRedactionPayload: pre, err: err, ran: true}
	if err != nil || result.IsBlocked || !sessionEnabled {
		*valCtx = bareCtx
		return bare, false
	}

	sess := <-sessCh
	if !sess.ran {
		*valCtx = bareCtx
		return bare, false
	}
	// Restore the reporting flags so callers that report from valCtx behave as before.
	sessCtx.SkipThreat = valCtx.SkipThreat
	sessCtx.DeferRequestThreatReport = valCtx.DeferRequestThreatReport
	*valCtx = sessCtx
	if sess.err != nil {
		return sess, false
	}
	s.reportSessionVerdict(valCtx, sess.result, result.ModifiedPayload != "")
	return sess, sess.result.IsBlocked
}

// reportSessionVerdict reports what a winning (muted) session pass found: its block,
// or else its redactions. Redactions are skipped when the bare pass already redacted,
// since the bare pass reported that finding itself. reportCtx is the session pass's
// context, which already carries the payloads that pass evaluated and produced.
func (s *Service) reportSessionVerdict(reportCtx *mcp.ValidationContext, result *mcp.ProcessResult, bareRedacted bool) {
	if s.processor == nil || result == nil {
		return
	}
	var reports []*mcp.ValidationResult
	switch {
	case result.IsBlocked:
		reports = []*mcp.ValidationResult{{Allowed: false, Metadata: result.Metadata, Behaviour: result.Behaviour}}
	case bareRedacted:
	case len(result.PendingThreatReports) > 0:
		reports = result.PendingThreatReports
	case result.ModifiedPayload != "" && result.Metadata.PolicyName != "":
		// Response-side redactions are never deferred; rebuild from the merged result.
		// reportCtx.ResponsePayload already holds the redacted response.
		reports = []*mcp.ValidationResult{{Allowed: true, Modified: true, Metadata: result.Metadata, Behaviour: result.Behaviour}}
	}
	if len(reports) == 0 {
		return
	}
	s.processor.ReportPendingRequestThreats(reportCtx, reports)
}

// ValidateRequest validates a request against guardrail policies. Returns (result,
// activityID, err); activityID is non-empty only for a pending Human Approval verdict.
func (s *Service) ValidateRequest(ctx context.Context, params *models.ValidateRequestParams, sessionID string, requestID string) (*mcp.ValidationResult, string, error) {
	start := time.Now()
	payload := params.RequestPayload
	contextSource := params.ContextSource

	s.logger.Info("ValidateRequest - starting",
		zap.String("path", params.Path),
		zap.String("method", params.Method),
		zap.String("account", params.AktoAccountID),
		zap.String("contextSource", contextSource),
		zap.String("sessionID", sessionID),
		zap.String("requestID", requestID),
		zap.String("ip", params.IP),
		zap.String("destIp", params.DestIP),
		zap.String("statusCode", params.StatusCode),
		zap.String("source", params.Source),
		zap.String("direction", params.Direction),
		zap.String("tag", params.Tag),
		zap.String("aktoVxlanId", params.AktoVxlanID),
		zap.Bool("skipThreat", params.EffectiveSkipThreat()))

	// A request that names policies is never path-skipped: named policies are always enforced.
	if s.skipPaths.enabled() && strings.TrimSpace(params.PolicyName) == "" {
		host := hostFromRequestHeaders(params.RequestHeaders)
		if s.skipPaths.shouldSkip(host, params.Path) {
			s.logger.Info("ValidateRequest - host+path in GUARDRAILS_SKIP_PATHS, skipping guardrails",
				zap.String("host", host), zap.String("path", params.Path), zap.String("method", params.Method))
			return &mcp.ValidationResult{Allowed: true, ModifiedPayload: payload}, "", nil
		}
	}

	// if result, isMalicious := session.CheckAndHandleMaliciousSession(s.sessionMgr, s.logger, sessionID, requestID, payload); isMalicious {
	// 	s.logger.Info("ValidateRequest - session already malicious, blocking request",
	// 		zap.String("path", params.Path),
	// 		zap.String("method", params.Method),
	// 		zap.String("sessionID", sessionID),
	// 		zap.String("requestID", requestID))
	// 	return result, "", nil
	// }

	session.TrackRequestOnly(s.sessionMgr, sessionID, requestID, payload)

	payloadBare := s.extractPayloadForValidation(payload, params.Method, params.Path, true)
	s.logger.Info("ValidateRequest - payload prepared for validation",
		zap.String("path", params.Path),
		zap.String("method", params.Method),
		zap.String("payloadBare", payloadBare))

	// Get cached policies (refreshes if stale)
	policiesStart := time.Now()
	policies, auditPolicies, compiledRules, hasAuditRules, err := s.getCachedPolicies(contextSource)
	if err != nil {
		s.logger.Error("ValidateRequest - failed to load policies",
			zap.String("path", params.Path),
			zap.String("method", params.Method),
			zap.String("account", params.AktoAccountID),
			zap.String("contextSource", contextSource),
			zap.String("sessionID", sessionID),
			zap.Int64("latencyMs", time.Since(policiesStart).Milliseconds()),
			zap.Error(err))
		return nil, "", fmt.Errorf("failed to load policies: %w", err)
	}

	mcpAllowedHostList, err := s.getMcpAllowedHostList()
	if err != nil {
		s.logger.Error("ValidateRequest - failed to get MCP allowed host list",
			zap.String("path", params.Path),
			zap.String("method", params.Method),
			zap.String("account", params.AktoAccountID),
			zap.String("contextSource", contextSource),
			zap.String("sessionID", sessionID),
			zap.Error(err))
		return nil, "", fmt.Errorf("failed to get MCP allowed host list: %w", err)
	}
	s.logger.Info("ValidateRequest - loaded policies",
		zap.String("contextSource", contextSource),
		zap.Int("policiesCount", len(policies)),
		zap.Strings("policyNames", policyNames(policies)),
		zap.Int64("latencyMs", time.Since(policiesStart).Milliseconds()))

	// Create validation context with full request metadata (matching batch flow)
	valCtx := s.validationContextFromParams(params, sessionID, payloadBare, params.ResponsePayload, "ValidateRequest", mcpAllowedHostList, compiledRules)
	s.preparePrompt(valCtx, params.RequestPayload, true)
	if payloadBare != params.RequestPayload {
		valCtx.CaptureRequestScanContext(params.RequestPayload)
	}

	// Narrow to the policies that apply to this server/device/user (or that the request names)
	// so all subsequent checks only fire for rules that belong to them.
	policies, ok := s.enforcedPolicies(policies, valCtx, params.PolicyName)
	if !ok {
		return &mcp.ValidationResult{Allowed: true, ModifiedPayload: payload}, "", nil
	}
	if isShellToolCall(params.RequestPayload) {
		policies = withoutPromptInjection(policies)
	}

	// [GUARDRAIL_FLOW] 2/3 — policies that APPLY to this request after server/device/approval filtering.
	s.logger.Info("[GUARDRAIL_FLOW] policies applied to request",
		zap.String("mcpServerName", valCtx.McpServerName),
		zap.String("sessionID", sessionID),
		zap.Int("appliedCount", len(policies)),
		zap.Strings("appliedPolicies", policyNames(policies)))

	// Check account-type guardrail after server filtering so the policy's server
	// selection is respected (a personal-account policy scoped to server A should
	// not block requests arriving on server B).
	// Alert policies never stop the request: their guard-check hits are reported here and the
	// checks below enforce only the policies that can block.
	enforcing, alerting := partitionAlertPolicies(policies)
	s.reportAlertGuardChecks(alerting, valCtx.Tag, valCtx.FullRequest, guardReport{
		payload: payloadBare, ip: params.IP, path: params.Path, method: params.Method,
		statusCode: params.StatusCode, contextSource: params.ContextSource,
		host: extractHostHeader(valCtx.RequestHeaders), sessionID: sessionID,
		headers: valCtx.RequestHeaders, skipThreat: params.EffectiveSkipThreat(),
	})
	if policyName, matchedPattern, hit := s.matchBlockedHost(params, valCtx, alerting); hit {
		s.reportGuardThreat(params, valCtx, payloadBare, sessionID,
			blockedHostMetadata(policyName, matchedPattern, string(mcp.BehaviourAlert)), string(mcp.BehaviourAlert))
	}
	if model, policyName, matchedPattern, hit := s.matchBlockedModel(params, valCtx, alerting); hit {
		s.reportGuardThreat(params, valCtx, payloadBare, sessionID,
			blockedModelMetadata(policyName, model, matchedPattern, string(mcp.BehaviourAlert)), string(mcp.BehaviourAlert))
	}

	if policyName, blocked := s.resolvePersonalAccountBlock(enforcing, valCtx.Tag, valCtx.FullRequest, params.Path, sessionID); blocked {
		result := s.reportAndBlockPersonalAccount(ctx, params, payloadBare, sessionID, requestID, policyName, behaviourForPolicy(policies, policyName), severityForPolicy(policies, policyName))
		result, activityID := s.pendingIfHumanApproval(ctx, result, policies, valCtx, params, payloadBare, sessionID)
		s.applyBlockedMessageWithBudget(ctx, result, enforcing, valCtx, payloadBare, false)
		return result, activityID, nil
	}

	// Public-share guardrail: block a share request that sets public visibility.
	if policyName, blocked := s.resolvePublicShareBlock(enforcing, params.Path, params.Method, payloadBare, sessionID); blocked {
		result := s.reportAndBlockPublicShare(params, payloadBare, sessionID, requestID, policyName, behaviourForPolicy(policies, policyName), severityForPolicy(policies, policyName))
		result, activityID := s.pendingIfHumanApproval(ctx, result, policies, valCtx, params, payloadBare, sessionID)
		s.applyBlockedMessageWithBudget(ctx, result, enforcing, valCtx, payloadBare, false)
		return result, activityID, nil
	}

	// Host blocklist (block-only). Evaluated after server filtering so only rules from
	// policies scoped to this server are considered.
	if blockResult := s.checkBlockedHost(params, valCtx, payloadBare, sessionID, requestID, enforcing); blockResult != nil {
		blockResult, activityID := s.pendingIfHumanApproval(ctx, blockResult, policies, valCtx, params, payloadBare, sessionID)
		s.applyBlockedMessageWithBudget(ctx, blockResult, enforcing, valCtx, payloadBare, false)
		return blockResult, activityID, nil
	}

	// Model restrictions (block list or allow-list), from policies scoped to this request.
	// A request whose model is unknown is not checked.
	if blockResult := s.checkBlockedModel(params, valCtx, payloadBare, sessionID, requestID, enforcing); blockResult != nil {
		blockResult, activityID := s.pendingIfHumanApproval(ctx, blockResult, policies, valCtx, params, payloadBare, sessionID)
		s.applyBlockedMessageWithBudget(ctx, blockResult, enforcing, valCtx, payloadBare, false)
		return blockResult, activityID, nil
	}

	if blockResult := s.checkRejectedLLM(params, valCtx, payloadBare, sessionID, requestID); blockResult != nil {
		return blockResult, "", nil
	}
	if blockResult := s.checkRejectedAgent(params, valCtx, payloadBare, sessionID, requestID); blockResult != nil {
		return blockResult, "", nil
	}
	if blockResult := s.checkRejectedSkill(params, valCtx, payloadBare, sessionID, requestID); blockResult != nil {
		return blockResult, "", nil
	}

	// Anomaly detection: check each filtered policy's anomaly config.
	// Tool calls and errors are recorded per-policy so scoped limits are respected.
	if blockResult := s.checkToolCallAnomaly(ctx, params, sessionID, policies, contextSource); blockResult != nil {
		s.applyBlockedMessageWithBudget(ctx, blockResult, policies, valCtx, payloadBare, false)
		return blockResult, "", nil
	}

	s.logger.Info("ValidateRequest - calling ProcessRequest",
		zap.String("contextSource", contextSource),
		zap.String("path", params.Path),
		zap.String("method", params.Method),
		zap.String("sessionID", sessionID),
		zap.String("mcpServerName", valCtx.McpServerName),
		zap.Int("policiesCount", len(policies)),
		zap.Strings("policyNames", policyNames(policies)),
		zap.Int("auditPoliciesCount", len(auditPolicies)),
		zap.Int("compiledRulesCount", len(compiledRules)),
		zap.Bool("hasAuditRules", hasAuditRules),
		zap.Bool("skipThreat", params.EffectiveSkipThreat()),
		zap.Int("reqHeadersCount", len(valCtx.RequestHeaders)),
		zap.Int("respHeadersCount", len(valCtx.ResponseHeaders)))

	firstPrompt := s.startFirstPrompt(ctx, params, valCtx, policies, payloadBare)

	processStart := time.Now()
	procCtx, cancelProc := s.withValidationDeadline(ctx)
	defer cancelProc()

	validate := func(vc *mcp.ValidationContext, extractedPayload string) (*mcp.ProcessResult, string, string, error) {
		eval, pre := s.redactIgnorePhrasesForEvaluation(extractedPayload, policies, "ValidateRequest", sessionID)
		vc.RequestPayload = eval
		result, err := s.processor.ProcessRequestParallel(procCtx, eval, vc, policies, auditPolicies, hasAuditRules)
		return result, eval, pre, err
	}
	summaryPayload := func() (string, bool) {
		rawWithSummary := session.GetModifiedPayloadWithSummary(s.sessionMgr, s.logger, payload, sessionID)
		if rawWithSummary == payload {
			return "", false
		}
		return s.extractPayloadForValidation(rawWithSummary, params.Method, params.Path, true), true
	}

	// Bare and session-summary passes run concurrently; a blocking bare verdict wins.
	outcome, sessionDrivenBlock := s.validateWithSessionPass(valCtx, sessionID, payloadBare, summaryPayload, validate)
	processResult, evalPayload, preRedactionPayload, err := outcome.result, outcome.evalPayload, outcome.preRedactionPayload, outcome.err
	if err != nil {
		s.logger.Error("ValidateRequest - ProcessRequestParallel failed",
			zap.String("sessionID", sessionID),
			zap.Int64("latencyMs", time.Since(processStart).Milliseconds()),
			zap.Error(err))
		return nil, "", fmt.Errorf("failed to process request: %w", err)
	}
	if outcome.fromSession {
		s.logger.Info("ValidateRequest - session summary payload validated",
			zap.String("sessionID", sessionID),
			zap.String("evalPayload", evalPayload))
	}
	finalPayload := s.reconcileIgnorePhraseRedaction(processResult.ModifiedPayload, evalPayload, preRedactionPayload, "ValidateRequest", sessionID)

	s.logger.Info("ValidateRequest - ProcessRequestParallel result",
		zap.String("path", params.Path),
		zap.String("method", params.Method),
		zap.String("sessionID", sessionID),
		zap.Bool("isBlocked", processResult.IsBlocked),
		zap.Bool("shouldForward", processResult.ShouldForward),
		zap.Bool("payloadModified", finalPayload != "" && finalPayload != payload),
		zap.Int64("latencyMs", time.Since(processStart).Milliseconds()))

	if processResult.IsBlocked {
		s.logger.Warn("ValidateRequest - request blocked by guardrails",
			zap.String("path", params.Path),
			zap.String("method", params.Method),
			zap.String("account", params.AktoAccountID),
			zap.String("contextSource", contextSource),
			zap.String("sessionID", sessionID),
			zap.Any("blockedResponse", processResult.BlockedResponse))
	}

	// Track blocked response if request was blocked
	session.TrackBlockedResponse(s.sessionMgr, s.logger, sessionID, requestID, processResult, sessionDrivenBlock)

	// Convert ProcessResult to ValidationResult. finalPayload is processResult.ModifiedPayload
	// with any ignore-phrase placeholders reconciled back to real text (or discarded in
	// favor of the untouched pre-redaction payload) — see reconciliation above.
	result := &mcp.ValidationResult{
		Allowed: !processResult.IsBlocked,
		// Compared against preRedactionPayload, not the caller's raw payload: what the
		// processor scanned already differs from it by session-summary injection and
		// payload extraction, and neither is a detection. Comparing against the raw
		// payload reported Modified=true for a clean request whose only change was an
		// ignore-phrase reconcile — and /api/validate/file now blocks on Modified.
		// Matches ValidateRequestWithPolicy, which already compares this way.
		Modified:        finalPayload != "" && finalPayload != preRedactionPayload,
		ModifiedPayload: finalPayload,
		Reason:          extractReasonFromBlockedResponse(processResult.BlockedResponse),
		Metadata:        processResult.Metadata,
		Behaviour:       processResult.Behaviour,
		// The allow failed open on a check that didn't run; /api/validate/file must not cache it.
		Incomplete: processResult.Incomplete,
	}

	s.logger.Info("ValidateRequest - completed",
		zap.String("path", params.Path),
		zap.String("method", params.Method),
		zap.String("account", params.AktoAccountID),
		zap.String("sessionID", sessionID),
		zap.String("requestID", requestID),
		zap.Bool("allowed", result.Allowed),
		zap.Bool("modified", result.Modified),
		zap.String("behaviour", result.Behaviour),
		zap.String("reason", result.Reason),
		zap.Int("policyCount", len(policies)),
		zap.Int64("policiesMs", time.Since(policiesStart).Milliseconds()),
		zap.Int64("processMs", time.Since(processStart).Milliseconds()),
		zap.Int64("totalLatencyMs", time.Since(start).Milliseconds()))

	totalMs := time.Since(start).Milliseconds()
	if totalMs >= 1500 {
		s.logger.Warn("ValidateRequest - slow",
			zap.String("path", params.Path),
			zap.String("method", params.Method),
			zap.String("account", params.AktoAccountID),
			zap.String("sessionID", sessionID),
			zap.Int("policyCount", len(policies)),
			zap.Int64("policiesMs", time.Since(policiesStart).Milliseconds()),
			zap.Int64("processMs", time.Since(processStart).Milliseconds()),
			zap.Int64("totalLatencyMs", totalMs),
			zap.Bool("allowed", result.Allowed))
	}

	result, activityID := s.pendingIfHumanApproval(ctx, result, policies, valCtx, params, payloadBare, sessionID)
	// Browser-extension traffic that inlined file-attachment content can only be enforced by
	// blocking — a mask or alert verdict is unenforceable on that payload shape. Skipped for a
	// pending approval, which owns its own response. See upgradeBrowserAttachmentVerdict.
	if activityID == "" {
		s.upgradeBrowserAttachmentVerdict(result, params, sessionID)
		s.applyBlockedMessage(procCtx, result, policies, valCtx, payloadBare, false)
	}
	s.finishFirstPrompt(ctx, firstPrompt, params, valCtx, payloadBare, sessionID, result)
	if activityID == "" && session.ShouldGenerateRequestSummary(result) {
		if text := session.RequestSummaryInput(payload, finalPayload, result); text != "" {
			session.GenerateSummaryAsync(s.sessionMgr, s.logger, sessionID, text, true)
		}
	}
	return result, activityID, nil
}

// ValidateResponse validates a response against guardrail policies — see ValidateRequest
// for the (result, activityID, err) contract.
func (s *Service) ValidateResponse(ctx context.Context, params *models.ValidateRequestParams, responseBody string, sessionID string, requestID string) (*mcp.ValidationResult, string, error) {
	start := time.Now()
	contextSource := params.ContextSource

	s.logger.Info("ValidateResponse - starting",
		zap.String("path", params.Path),
		zap.String("method", params.Method),
		zap.String("account", params.AktoAccountID),
		zap.String("contextSource", contextSource),
		zap.String("sessionID", sessionID),
		zap.String("requestID", requestID),
		zap.String("ip", params.IP),
		zap.String("destIp", params.DestIP),
		zap.String("statusCode", params.StatusCode),
		zap.String("source", params.Source),
		zap.String("direction", params.Direction),
		zap.String("tag", params.Tag),
		zap.String("aktoVxlanId", params.AktoVxlanID),
		zap.Bool("skipThreat", params.EffectiveSkipThreat()))

	// A request that names policies is never path-skipped: named policies are always enforced.
	if s.skipPaths.enabled() && strings.TrimSpace(params.PolicyName) == "" {
		host := hostFromRequestHeaders(params.RequestHeaders)
		if s.skipPaths.shouldSkip(host, params.Path) {
			s.logger.Info("ValidateResponse - host+path in GUARDRAILS_SKIP_PATHS, skipping guardrails",
				zap.String("host", host), zap.String("path", params.Path), zap.String("method", params.Method))
			return &mcp.ValidationResult{Allowed: true, ModifiedPayload: responseBody}, "", nil
		}
	}

	// Get cached policies (refreshes if stale)
	policiesStart := time.Now()
	policies, _, compiledRules, _, err := s.getCachedPolicies(contextSource)
	if err != nil {
		s.logger.Error("ValidateResponse - failed to load policies",
			zap.String("path", params.Path),
			zap.String("method", params.Method),
			zap.String("account", params.AktoAccountID),
			zap.String("contextSource", contextSource),
			zap.String("sessionID", sessionID),
			zap.Int64("latencyMs", time.Since(policiesStart).Milliseconds()),
			zap.Error(err))
		return nil, "", fmt.Errorf("failed to load policies: %w", err)
	}

	s.logger.Info("ValidateResponse - loaded policies",
		zap.String("contextSource", contextSource),
		zap.Int("policiesCount", len(policies)),
		zap.Strings("policyNames", policyNames(policies)),
		zap.Int64("latencyMs", time.Since(policiesStart).Milliseconds()))

	mcpAllowedHostList, err := s.getMcpAllowedHostList()
	if err != nil {
		s.logger.Error("ValidateResponse - failed to get MCP allowed host list",
			zap.String("path", params.Path),
			zap.String("method", params.Method),
			zap.String("account", params.AktoAccountID),
			zap.String("contextSource", contextSource),
			zap.String("sessionID", sessionID),
			zap.Error(err))
		return nil, "", fmt.Errorf("failed to get MCP allowed host list: %w", err)
	}

	// Create validation context with full request metadata (matching batch flow)
	valCtx := s.validationContextFromParams(params, sessionID, params.RequestPayload, responseBody, "ValidateResponse", mcpAllowedHostList, compiledRules)
	s.preparePrompt(valCtx, params.RequestPayload, false)

	// Narrow to the policies that apply to this server/device/user (or that the request names).
	policies, ok := s.enforcedPolicies(policies, valCtx, params.PolicyName)
	if !ok {
		return &mcp.ValidationResult{Allowed: true, ModifiedPayload: responseBody}, "", nil
	}

	s.logger.Info("ValidateResponse - calling ProcessResponse",
		zap.String("path", params.Path),
		zap.String("method", params.Method),
		zap.String("sessionID", sessionID),
		zap.String("mcpServerName", valCtx.McpServerName),
		zap.Int("policiesCount", len(policies)),
		zap.Strings("policyNames", policyNames(policies)),
		zap.Bool("skipThreat", params.EffectiveSkipThreat()),
		zap.Int("reqHeadersCount", len(valCtx.RequestHeaders)),
		zap.Int("respHeadersCount", len(valCtx.ResponseHeaders)))

	responseBodyBare := s.extractPayloadForValidation(responseBody, params.Method, params.Path, false)
	s.logger.Info("ValidateResponse - payload prepared for validation",
		zap.String("path", params.Path),
		zap.String("method", params.Method),
		zap.String("payloadToValidate", responseBodyBare))

	processStart := time.Now()
	procCtx, cancelProc := s.withValidationDeadline(ctx)
	defer cancelProc()

	validate := func(vc *mcp.ValidationContext, extractedPayload string) (*mcp.ProcessResult, string, string, error) {
		eval, pre := s.redactIgnorePhrasesForEvaluation(extractedPayload, policies, "ValidateResponse", sessionID)
		result, err := s.processor.ProcessResponseParallel(procCtx, eval, vc, policies)
		return result, eval, pre, err
	}
	summaryPayload := func() (string, bool) {
		rawWithSummary := session.GetModifiedPayloadWithSummary(s.sessionMgr, s.logger, responseBody, sessionID)
		if rawWithSummary == responseBody {
			return "", false
		}
		return s.extractPayloadForValidation(rawWithSummary, params.Method, params.Path, false), true
	}

	// Bare and session-summary passes run concurrently; a blocking bare verdict wins.
	outcome, sessionContextBlock := s.validateWithSessionPass(valCtx, sessionID, responseBodyBare, summaryPayload, validate)
	processResult, evalPayload, preRedactionPayload, err := outcome.result, outcome.evalPayload, outcome.preRedactionPayload, outcome.err
	if err != nil {
		s.logger.Error("ValidateResponse - ProcessResponseParallel failed",
			zap.String("path", params.Path),
			zap.String("method", params.Method),
			zap.String("account", params.AktoAccountID),
			zap.String("sessionID", sessionID),
			zap.Int64("latencyMs", time.Since(processStart).Milliseconds()),
			zap.Error(err))
		return nil, "", fmt.Errorf("failed to process response: %w", err)
	}
	if outcome.fromSession {
		s.logger.Info("ValidateResponse - session summary payload validated",
			zap.String("sessionID", sessionID),
			zap.String("evalPayload", evalPayload))
	}

	finalResponsePayload := s.reconcileIgnorePhraseRedaction(processResult.ModifiedPayload, evalPayload, preRedactionPayload, "ValidateResponse", sessionID)

	s.logger.Info("ValidateResponse - ProcessResponseParallel result",
		zap.String("path", params.Path),
		zap.String("method", params.Method),
		zap.String("sessionID", sessionID),
		zap.Bool("isBlocked", processResult.IsBlocked),
		zap.Int64("latencyMs", time.Since(processStart).Milliseconds()))

	responseAllowed := !processResult.IsBlocked
	responseModified := finalResponsePayload != "" && finalResponsePayload != responseBody
	session.TrackResponseAndGenerateSummary(
		s.sessionMgr, s.logger, sessionID, requestID, responseBody,
		sessionContextBlock, processResult,
		finalResponsePayload, responseAllowed, responseModified,
	)

	// Anomaly detection: record error if tool call returned error status (4xx/5xx).
	// Uses the same filtered policies from the request path.
	if blockResult := s.checkErrorAnomaly(ctx, params, sessionID, policies, contextSource); blockResult != nil {
		s.applyBlockedMessage(procCtx, blockResult, policies, valCtx, responseBodyBare, true)
		return blockResult, "", nil
	}

	// Convert ProcessResult to ValidationResult for backward compatibility
	result := &mcp.ValidationResult{
		Allowed:         responseAllowed,
		Modified:        responseModified,
		ModifiedPayload: finalResponsePayload,
		Reason:          extractReasonFromBlockedResponse(processResult.BlockedResponse),
		Metadata:        processResult.Metadata,
		Behaviour:       processResult.Behaviour,
		Incomplete:      processResult.Incomplete,
	}

	s.logger.Info("ValidateResponse - completed",
		zap.String("path", params.Path),
		zap.String("method", params.Method),
		zap.String("account", params.AktoAccountID),
		zap.String("sessionID", sessionID),
		zap.String("requestID", requestID),
		zap.Bool("allowed", result.Allowed),
		zap.Bool("modified", result.Modified),
		zap.String("behaviour", result.Behaviour),
		zap.String("reason", result.Reason),
		zap.Int64("totalLatencyMs", time.Since(start).Milliseconds()))

	result, activityID := s.pendingIfHumanApproval(ctx, result, policies, valCtx, params, responseBodyBare, sessionID)
	s.applyBlockedMessage(procCtx, result, policies, valCtx, responseBodyBare, true)
	return result, activityID, nil
}

// ValidateRequestWithPolicy validates a request payload with an optional provided policy
// The provided policy is merged with cached policies (provided policy takes precedence)
func (s *Service) ValidateRequestWithPolicy(
	ctx context.Context,
	payload string,
	contextSource string,
	sessionID string,
	requestID string,
	skipThreat bool,
	providedPolicy *mcp.GuardrailsPolicy,
) (*mcp.ValidationResult, error) {
	s.logger.Info("Validating request payload with provided policy",
		zap.String("sessionID", sessionID),
		zap.String("requestID", requestID),
		zap.String("policyName", providedPolicy.Name))

	// if result, isMalicious := session.CheckAndHandleMaliciousSession(s.sessionMgr, s.logger, sessionID, requestID, payload); isMalicious {
	// 	s.logger.Info("ValidateRequestWithPolicy - session already malicious, blocking request",
	// 		zap.String("sessionID", sessionID),
	// 		zap.String("requestID", requestID))
	// 	return result, nil
	// }

	session.TrackRequestOnly(s.sessionMgr, sessionID, requestID, payload)

	// Log the provided policy structure before conversion
	policyJSON, _ := json.Marshal(providedPolicy)
	s.logger.Info("Provided policy before conversion",
		zap.String("policyName", providedPolicy.Name),
		zap.String("policyJSON", string(policyJSON)),
		zap.Any("piiTypes", providedPolicy.PIITypes),
		zap.Bool("active", providedPolicy.Active),
		zap.Bool("applyOnRequest", providedPolicy.ApplyOnRequest),
		zap.Bool("applyOnResponse", providedPolicy.ApplyOnResponse))

	// Convert provided policy to types.Policy
	providedPolicyConverted := mcp.ConvertGuardrailsToPolicy(providedPolicy)

	// Log the converted policy structure
	convertedPolicyJSON, _ := json.Marshal(providedPolicyConverted)
	s.logger.Info("Converted policy after conversion",
		zap.String("policyName", providedPolicy.Name),
		zap.String("convertedPolicyJSON", string(convertedPolicyJSON)),
		zap.Int("requestPayloadFilters", len(providedPolicyConverted.Filters.RequestPayload)),
		zap.Int("responsePayloadFilters", len(providedPolicyConverted.Filters.ResponsePayload)))

	// Use only the provided policy (no cached policies)
	policies := []types.Policy{providedPolicyConverted}
	auditPolicies := make(map[string]*types.AuditPolicy)
	hasAuditRules := false

	s.logger.Info("Using only provided policy (no cached policies)",
		zap.String("policyName", providedPolicy.Name),
		zap.Int("totalPolicies", len(policies)))

	mcpAllowedHostList, err := s.getMcpAllowedHostList()
	if err != nil {
		s.logger.Error("Failed to get MCP allowed host list", zap.Error(err))
		return nil, fmt.Errorf("failed to get MCP allowed host list: %w", err)
	}

	// Create validation context with skipThreat flag
	valCtx := &mcp.ValidationContext{
		ContextSource: types.ContextSource(contextSource),
		SessionID:     sessionID,
		SkipThreat:    skipThreat,
		AllowedLists:  mcpAllowedHostList,
		// The playground shows what the policy detects, so an alert policy's verdict comes back.
		InlineAlerts: true,
	}

	// Log detailed filter information
	if len(providedPolicyConverted.Filters.RequestPayload) > 0 {
		s.logger.Info("Request payload filters in converted policy",
			zap.Int("count", len(providedPolicyConverted.Filters.RequestPayload)))
		for i, filter := range providedPolicyConverted.Filters.RequestPayload {
			// Log full filter details including Config
			filterJSON, _ := json.Marshal(filter)
			s.logger.Info("Request filter details",
				zap.Int("index", i),
				zap.String("type", filter.Type),
				zap.String("pattern", filter.Pattern),
				zap.String("action", filter.Action),
				zap.String("description", filter.Description),
				zap.Bool("caseSensitive", filter.CaseSensitive),
				zap.String("replacement", filter.Replacement),
				zap.Any("config", filter.Config),
				zap.String("fullFilterJSON", string(filterJSON)))
		}
	} else {
		s.logger.Warn("No request payload filters found in converted policy - this might be why guardrails aren't working!")
	}

	s.logger.Info("Calling ProcessRequest with provided policy only",
		zap.Int("policiesCount", len(policies)),
		zap.Int("auditPoliciesCount", len(auditPolicies)),
		zap.Bool("hasAuditRules", hasAuditRules),
		zap.Bool("skipThreat", skipThreat),
		zap.Int("requestFiltersCount", len(providedPolicyConverted.Filters.RequestPayload)),
		zap.Int("responseFiltersCount", len(providedPolicyConverted.Filters.ResponsePayload)))

	matchersByPolicy := compileIgnorePhraseMatchersByPolicy(policies)

	validate := func(vc *mcp.ValidationContext, candidatePayload string) (*mcp.ProcessResult, string, string, error) {
		eval, pre := s.redactIgnorePhrasesForEvaluationWithMatchers(candidatePayload, policies, matchersByPolicy, "ValidateRequestWithPolicy", sessionID)
		result, err := s.processor.ProcessRequest(ctx, eval, vc, policies, auditPolicies, hasAuditRules)
		return result, eval, pre, err
	}
	summaryPayload := func() (string, bool) {
		rawWithSummary := session.GetModifiedPayloadWithSummary(s.sessionMgr, s.logger, payload, sessionID)
		return rawWithSummary, rawWithSummary != payload
	}

	// Bare and session-summary passes run concurrently; a blocking bare verdict wins.
	outcome, sessionDrivenBlock := s.validateWithSessionPass(valCtx, sessionID, payload, summaryPayload, validate)
	processResult, payloadToValidate, preRedactionPayload, err := outcome.result, outcome.evalPayload, outcome.preRedactionPayload, outcome.err
	if err != nil {
		s.logger.Error("ProcessRequest failed", zap.Error(err))
		return nil, fmt.Errorf("failed to process request: %w", err)
	}
	if outcome.fromSession {
		s.logger.Info("ValidateRequestWithPolicy - session summary payload validated",
			zap.String("sessionID", sessionID),
			zap.String("payloadToValidate", payloadToValidate))
	}

	// Log detailed ProcessRequest result
	processResultJSON, _ := json.Marshal(processResult)
	s.logger.Info("ProcessRequest result",
		zap.Bool("isBlocked", processResult.IsBlocked),
		zap.Bool("shouldForward", processResult.ShouldForward),
		zap.String("modifiedPayload", processResult.ModifiedPayload),
		zap.Any("blockedResponse", processResult.BlockedResponse),
		zap.String("behaviour", processResult.Behaviour),
		zap.String("fullProcessResultJSON", string(processResultJSON)))

	// Reconcile ignore-phrase redaction: the real origin must never see a placeholder.
	finalPayload := s.reconcileIgnorePhraseRedaction(processResult.ModifiedPayload, payloadToValidate, preRedactionPayload, "ValidateRequestWithPolicy", sessionID)

	// Convert ProcessResult to ValidationResult
	result := &mcp.ValidationResult{
		Allowed:         !processResult.IsBlocked,
		Modified:        finalPayload != "" && finalPayload != preRedactionPayload,
		ModifiedPayload: finalPayload,
		Reason:          extractReasonFromBlockedResponse(processResult.BlockedResponse),
		Metadata:        processResult.Metadata,
		Behaviour:       processResult.Behaviour,
	}

	session.TrackBlockedResponse(s.sessionMgr, s.logger, sessionID, requestID, processResult, sessionDrivenBlock)

	s.logger.Info("Request validation completed with provided policy",
		zap.Bool("allowed", result.Allowed),
		zap.Bool("modified", result.Modified),
		zap.String("behaviour", result.Behaviour),
		zap.String("sessionID", sessionID))

	if session.ShouldGenerateRequestSummary(result) {
		if text := session.RequestSummaryInput(payload, finalPayload, result); text != "" {
			session.GenerateSummaryAsync(s.sessionMgr, s.logger, sessionID, text, true)
		}
	}

	return result, nil
}

// ValidateBatch validates a batch of request/response pairs
func (s *Service) ValidateBatch(ctx context.Context, batchData []models.IngestDataBatch, contextSource string, skipThreat bool) ([]ValidationBatchResult, error) {
	s.logger.Debug("ValidateBatch - starting batch validation",
		zap.String("contextSource", contextSource),
		zap.Int("batchSize", len(batchData)))

	s.logger.Info("Validating batch data",
		zap.Int("count", len(batchData)),
		zap.String("contextSource", contextSource),
		zap.Bool("skipThreat", skipThreat))

	type batchPolicyBundle struct {
		policies      []types.Policy
		auditPolicies map[string]*types.AuditPolicy
		compiledRules map[string]*regexp.Regexp
		hasAuditRules bool
	}
	policyByContext := make(map[string]batchPolicyBundle)

	results := make([]ValidationBatchResult, 0, len(batchData))

	for i, data := range batchData {
		itemContextSource := ResolveIngestContextSource(data, contextSource)
		bundle, ok := policyByContext[itemContextSource]
		if !ok {
			policies, auditPolicies, compiledRules, hasAuditRules, err := s.getCachedPolicies(itemContextSource)
			if err != nil {
				s.logger.Error("ValidateBatch - failed to load policies",
					zap.String("contextSource", itemContextSource),
					zap.Error(err))
				return nil, fmt.Errorf("failed to load policies: %w", err)
			}
			bundle = batchPolicyBundle{
				policies:      policies,
				auditPolicies: auditPolicies,
				compiledRules: compiledRules,
				hasAuditRules: hasAuditRules,
			}
			policyByContext[itemContextSource] = bundle
			s.logger.Debug("ValidateBatch - loaded policies for contextSource",
				zap.String("contextSource", itemContextSource),
				zap.Int("policiesCount", len(policies)),
				zap.Int("auditPoliciesCount", len(auditPolicies)),
				zap.Strings("policyNames", policyNames(policies)))
		}
		policies := bundle.policies
		auditPolicies := bundle.auditPolicies
		compiledRules := bundle.compiledRules
		hasAuditRules := bundle.hasAuditRules
		result := ValidationBatchResult{
			Index:  i,
			Method: data.Method,
			Path:   data.Path,
		}

		// Parse status code
		statusCode := 0
		if data.StatusCode != "" {
			fmt.Sscanf(data.StatusCode, "%d", &statusCode)
		}

		// Parse headers (simplified - assumes JSON format)
		reqHeaders := make(map[string]string)
		respHeaders := make(map[string]string)
		if data.RequestHeaders != "" {
			json.Unmarshal([]byte(data.RequestHeaders), &reqHeaders)
		}
		if data.ResponseHeaders != "" {
			json.Unmarshal([]byte(data.ResponseHeaders), &respHeaders)
		}

		// Extract host header for McpServerName
		mcpServerName := extractHostHeader(reqHeaders)

		mcpAllowedHostList, err := s.getMcpAllowedHostList()
		if err != nil {
			s.logger.Error("Failed to get MCP allowed host list", zap.Error(err))
			return nil, fmt.Errorf("failed to get MCP allowed host list: %w", err)
		}

		// Create validation context with actual data and skipThreat flag
		valCtx := &mcp.ValidationContext{
			IP:                 data.IP,
			Endpoint:           data.Path,
			Method:             data.Method,
			RequestHeaders:     reqHeaders,
			ResponseHeaders:    respHeaders,
			StatusCode:         statusCode,
			RequestPayload:     data.RequestPayload,
			ResponsePayload:    data.ResponsePayload,
			ContextSource:      types.ContextSource(itemContextSource),
			Tag:                data.Tag,
			McpServerName:      mcpServerName,
			AktoAccountID:      auth.AccountIDFromServiceToken(),
			SkipThreat:         skipThreat, // Set skipThreat directly in context
			AllowedLists:       mcpAllowedHostList,
			CompiledRegexRules: compiledRules,
		}

		s.preparePrompt(valCtx, data.RequestPayload, false)

		s.logger.Debug("ValidateBatch - created validation context for batch item",
			zap.Int("index", i),
			zap.String("contextSource", string(valCtx.ContextSource)),
			zap.String("method", data.Method),
			zap.String("path", data.Path))

		// Filter policies by MCP server name for this specific batch item
		itemPolicies := s.filterPoliciesByMcpServer(policies, mcpServerName)
		itemPolicies = s.filterPoliciesByDevice(itemPolicies, mcpServerName, reqHeaders)
		itemPolicies = s.filterPoliciesByAccountType(itemPolicies, valCtx)
		// Bypass "approval" policies whose server is already approved (allow, no threat).
		itemPolicies = s.filterApprovedServers(itemPolicies, mcpServerName)
		if isShellToolCall(data.RequestPayload) {
			itemPolicies = withoutPromptInjection(itemPolicies)
		}
		s.logger.Debug("ValidateBatch - applicable policies for server",
			zap.Int("index", i),
			zap.String("mcpServerName", mcpServerName),
			zap.Int("policiesCount", len(itemPolicies)),
			zap.Strings("policyNames", policyNames(itemPolicies)))

		var reqResult, respResult *mcp.ValidationResult

		// Validate request payload if present, unless the http-proxy caller opted out
		if data.RequestPayload != "" && data.RequestGuardrails != "false" {
			s.logger.Debug("Processing request",
				zap.Int("index", i),
				zap.String("method", data.Method),
				zap.String("path", data.Path),
				zap.String("payload", data.RequestPayload))

			reqPayload := s.extractPayloadForValidation(data.RequestPayload, data.Method, data.Path, true)
			if reqPayload != data.RequestPayload {
				valCtx.CaptureRequestScanContext(data.RequestPayload)
			}

			// Personal-account guardrail — shared with ValidateRequest via
			// resolvePersonalAccountBlock so the inline and ingest paths enforce it
			// identically. Blocking here bypasses the normal payload processing below.
			enforcing, alerting := partitionAlertPolicies(itemPolicies)
			s.reportAlertGuardChecks(alerting, data.Tag, valCtx.FullRequest, guardReport{
				payload: reqPayload, ip: data.IP, path: data.Path, method: data.Method,
				statusCode: data.StatusCode, contextSource: itemContextSource, host: mcpServerName,
				headers: reqHeaders, skipThreat: skipThreat,
			})
			if policyName, blocked := s.resolvePersonalAccountBlock(enforcing, data.Tag, valCtx.FullRequest, data.Path, ""); blocked {
				behaviour := behaviourForPolicy(itemPolicies, policyName)
				severity := severityForPolicy(itemPolicies, policyName)
				blockReason := personalAccountReason(behaviour)
				reqResult = &mcp.ValidationResult{
					Allowed:   false,
					Reason:    blockReason,
					Behaviour: behaviour,
					Metadata: types.ThreatMetadata{
						PolicyName:   policyName,
						RuleViolated: "BlockPersonalAccounts",
						Severity:     severity,
						Reason:       blockReason,
					},
				}
				s.applyBlockedMessageWithBudget(ctx, reqResult, enforcing, valCtx, reqPayload, false)
				result.RequestAllowed = false
				result.RequestReason = reqResult.Reason
				result.RequestBehaviour = behaviour
				s.reportPersonalAccountThreat(reqPayload, reqHeaders, data.IP, data.Path, data.Method,
					data.StatusCode, itemContextSource, mcpServerName, "", policyName, behaviour, severity, blockReason, skipThreat)
				results = append(results, result)
				continue
			}

			// Public-share guardrail — shared with ValidateRequest via resolvePublicShareBlock.
			if policyName, blocked := s.resolvePublicShareBlock(enforcing, data.Path, data.Method, reqPayload, ""); blocked {
				behaviour := behaviourForPolicy(itemPolicies, policyName)
				severity := severityForPolicy(itemPolicies, policyName)
				blockReason := publicShareReason(behaviour)
				reqResult = &mcp.ValidationResult{
					Allowed:   false,
					Reason:    blockReason,
					Behaviour: behaviour,
					Metadata: types.ThreatMetadata{
						PolicyName:   policyName,
						RuleViolated: "BlockPublicShare",
						Severity:     severity,
						Reason:       blockReason,
					},
				}
				s.applyBlockedMessageWithBudget(ctx, reqResult, enforcing, valCtx, reqPayload, false)
				result.RequestAllowed = false
				result.RequestReason = reqResult.Reason
				result.RequestBehaviour = behaviour
				s.reportPublicShareThreat(reqPayload, reqHeaders, data.IP, data.Path, data.Method,
					data.StatusCode, itemContextSource, mcpServerName, "", policyName, behaviour, severity, blockReason, skipThreat)
				results = append(results, result)
				continue
			}

			evalPayload, _ := s.redactIgnorePhrasesForEvaluation(reqPayload, itemPolicies, "ValidateBatch", "")
			processResult, err := s.processor.ProcessRequest(ctx, evalPayload, valCtx, itemPolicies, auditPolicies, hasAuditRules)
			if err != nil {
				s.logger.Error("Failed to validate request",
					zap.Int("index", i),
					zap.Error(err))
				result.RequestError = err.Error()
			} else {
				s.logger.Debug("ProcessRequest result",
					zap.Int("index", i),
					zap.Bool("isBlocked", processResult.IsBlocked),
					zap.String("behaviour", processResult.Behaviour),
					zap.String("modifiedPayload", processResult.ModifiedPayload))

				reqResult = &mcp.ValidationResult{
					Allowed:         !processResult.IsBlocked,
					Modified:        processResult.ModifiedPayload != "" && processResult.ModifiedPayload != data.RequestPayload,
					ModifiedPayload: processResult.ModifiedPayload,
					Reason:          extractReasonFromBlockedResponse(processResult.BlockedResponse),
					Metadata:        processResult.Metadata,
					Behaviour:       processResult.Behaviour,
				}
				s.applyBlockedMessageWithBudget(ctx, reqResult, itemPolicies, valCtx, reqPayload, false)
				result.RequestAllowed = reqResult.Allowed
				result.RequestModified = reqResult.Modified
				result.RequestModifiedPayload = reqResult.ModifiedPayload
				result.RequestReason = reqResult.Reason
				result.RequestBehaviour = reqResult.Behaviour
			}
		}

		// Validate response payload if present, unless the http-proxy caller opted out
		if data.ResponsePayload != "" && data.ResponseGuardrails != "false" {
			respPayload := s.extractPayloadForValidation(data.ResponsePayload, data.Method, data.Path, false)
			evalPayload, _ := s.redactIgnorePhrasesForEvaluation(respPayload, itemPolicies, "ValidateBatch", "")
			processResult, err := s.processor.ProcessResponse(ctx, evalPayload, valCtx, itemPolicies)
			if err != nil {
				s.logger.Error("Failed to validate response", zap.Error(err))
				result.ResponseError = err.Error()
			} else {
				respResult = &mcp.ValidationResult{
					Allowed:         !processResult.IsBlocked,
					Modified:        processResult.ModifiedPayload != "" && processResult.ModifiedPayload != data.ResponsePayload,
					ModifiedPayload: processResult.ModifiedPayload,
					Reason:          extractReasonFromBlockedResponse(processResult.BlockedResponse),
					Metadata:        processResult.Metadata,
					Behaviour:       processResult.Behaviour,
				}
				s.applyBlockedMessageWithBudget(ctx, respResult, itemPolicies, valCtx, respPayload, true)
				result.ResponseAllowed = respResult.Allowed
				result.ResponseModified = respResult.Modified
				result.ResponseModifiedPayload = respResult.ModifiedPayload
				result.ResponseReason = respResult.Reason
				result.ResponseBehaviour = respResult.Behaviour
			}
		}

		results = append(results, result)

		// Report threats to dashboard if detected
		shouldReport := false
		if reqResult != nil && (!reqResult.Allowed || reqResult.Modified) {
			shouldReport = true

			s.logger.Warn("Request blocked or modified by guardrails",
				zap.Int("index", i),
				zap.String("method", data.Method),
				zap.String("path", data.Path),
				zap.Bool("allowed", reqResult.Allowed),
				zap.Bool("modified", reqResult.Modified),
				zap.String("behaviour", reqResult.Behaviour),
				zap.String("reason", result.RequestReason))
		}

		if respResult != nil && (!respResult.Allowed || respResult.Modified) {
			shouldReport = true
			s.logger.Warn("Response blocked or modified by guardrails",
				zap.Int("index", i),
				zap.String("method", data.Method),
				zap.String("path", data.Path),
				zap.Bool("allowed", respResult.Allowed),
				zap.Bool("modified", respResult.Modified),
				zap.String("behaviour", respResult.Behaviour),
				zap.String("reason", result.ResponseReason))
		}

		if shouldReport {
			s.logger.Info("Threat detected",
				zap.String("method", data.Method),
				zap.String("path", data.Path))
		}
	}

	blockedRequests, blockedResponses := 0, 0
	for _, r := range results {
		if !r.RequestAllowed {
			blockedRequests++
		}
		if !r.ResponseAllowed {
			blockedResponses++
		}
	}
	s.logger.Info("ValidateBatch - completed",
		zap.Int("batchSize", len(batchData)),
		zap.String("contextSource", contextSource),
		zap.Int("blockedRequests", blockedRequests),
		zap.Int("blockedResponses", blockedResponses))

	return results, nil
}

// FetchPolicies fetches guardrail policies from database-abstractor
func (s *Service) FetchPolicies() error {
	s.logger.Info("Fetching guardrail policies from database-abstractor")

	policies, err := s.dbClient.FetchGuardrailPolicies()
	if err != nil {
		return err
	}

	s.logger.Info("Fetched guardrail policies", zap.Int("size", len(policies)))

	// TODO: Store or process policies as needed
	// The akto-gateway library might already handle policy loading from files
	// You may need to write policies to a file or configure the library differently

	return nil
}

// ValidationBatchResult represents the validation result for a single batch item
type ValidationBatchResult struct {
	Index                   int    `json:"index"`
	Method                  string `json:"method"`
	Path                    string `json:"path"`
	RequestBehaviour        string `json:"requestBehaviour,omitempty"`
	RequestAllowed          bool   `json:"requestAllowed"`
	RequestModified         bool   `json:"requestModified"`
	RequestModifiedPayload  string `json:"requestModifiedPayload,omitempty"`
	RequestReason           string `json:"requestReason,omitempty"`
	RequestError            string `json:"requestError,omitempty"`
	ResponseAllowed         bool   `json:"responseAllowed"`
	ResponseBehaviour       string `json:"responseBehaviour,omitempty"`
	ResponseModified        bool   `json:"responseModified"`
	ResponseModifiedPayload string `json:"responseModifiedPayload,omitempty"`
	ResponseReason          string `json:"responseReason,omitempty"`
	ResponseError           string `json:"responseError,omitempty"`
}

// extractReasonFromBlockedResponse drills into the BlockedResponse map
// produced by mcp-endpoint-shield's CreateBlockedResponse to retrieve the
// human-readable reason string (e.g. "PII detected", "Blocked by regex policy").
// Returns "" when the response is nil or the path doesn't exist.
func extractReasonFromBlockedResponse(blocked map[string]any) string {
	if blocked == nil {
		return ""
	}
	errObj, ok := blocked["error"].(map[string]any)
	if !ok {
		return ""
	}
	if msg, ok := errObj["message"].(string); ok && msg != "" {
		return msg
	}
	data, ok := errObj["data"].(map[string]any)
	if !ok {
		return ""
	}
	if reason, ok := data["reason"].(string); ok {
		return reason
	}
	return ""
}
