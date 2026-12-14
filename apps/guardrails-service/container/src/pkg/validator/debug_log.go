package validator

import (
	"fmt"
	"strings"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/models"
	"github.com/akto-api-security/guardrails-service/pkg/auth"
	"github.com/akto-api-security/guardrails-service/pkg/logsink"
	"go.uber.org/zap/zapcore"
)

const (
	checkedRequest           = "REQUEST"
	checkedResponse          = "RESPONSE"
	checkedRequestPolicyTest = "REQUEST (POLICY TEST)"

	decisionBlocked          = "BLOCKED"
	decisionModified         = "MODIFIED (REDACTED)"
	decisionAllowed          = "ALLOWED"
	decisionAllowedUnchecked = "ALLOWED (NOT FULLY CHECKED)"
	decisionPendingApproval  = "PENDING APPROVAL"
	decisionSkipped          = "SKIPPED"
	decisionError            = "ERROR"
)

type checkInfo struct {
	server   string
	policies []string
	skipped  string
}

func (c *checkInfo) applied(server string, policies []types.Policy) {
	if c == nil {
		return
	}
	c.server = server
	c.policies = policyNames(policies)
}

func (c *checkInfo) skip(why string) {
	if c != nil {
		c.skipped = why
	}
}

type checkLine struct {
	checked    string
	method     string
	path       string
	server     string
	source     string
	account    string
	requestID  string
	sessionID  string
	policies   []string
	skipped    string
	result     *mcp.ValidationResult
	activityID string
	err        error
	took       time.Duration
}

func checkDecision(c checkLine) string {
	r := c.result
	switch {
	case c.err != nil || r == nil:
		return decisionError
	case c.activityID != "":
		return decisionPendingApproval
	case !r.Allowed:
		return decisionBlocked
	case r.Modified:
		return decisionModified
	case c.skipped != "":
		return decisionSkipped
	case r.Incomplete:
		return decisionAllowedUnchecked
	default:
		return decisionAllowed
	}
}

func formatCheckLine(c checkLine) string {
	fields := [][2]string{
		{"DECISION", checkDecision(c)},
		{"CHECKED", c.checked},
		{"ENDPOINT", strings.TrimSpace(c.method + " " + c.path)},
		{"SERVER", c.server},
		{"POLICIES CHECKED", strings.Join(c.policies, ", ")},
	}
	if r := c.result; r != nil {
		fields = append(fields,
			[2]string{"VIOLATED POLICY", r.Metadata.PolicyName},
			[2]string{"RULE", r.Metadata.RuleViolated},
			[2]string{"REASON", r.Metadata.Reason},
			[2]string{"MESSAGE SHOWN", r.Reason},
			[2]string{"ACTION", r.Behaviour},
			[2]string{"SEVERITY", r.Metadata.Severity})
		if r.Metadata.RiskScore > 0 {
			fields = append(fields, [2]string{"RISK SCORE", fmt.Sprintf("%.2f", r.Metadata.RiskScore)})
		}
	}
	fields = append(fields, [2]string{"WHY SKIPPED", c.skipped})
	if c.err != nil {
		fields = append(fields, [2]string{"ERROR", c.err.Error()})
	}
	fields = append(fields,
		[2]string{"SOURCE", c.source},
		[2]string{"ACCOUNT", c.account},
		[2]string{"REQUEST ID", c.requestID},
		[2]string{"SESSION ID", c.sessionID})
	if c.took > 0 {
		fields = append(fields, [2]string{"TOOK", fmt.Sprintf("%dms", c.took.Milliseconds())})
	}

	parts := make([]string, 0, len(fields))
	for _, f := range fields {
		val := strings.Join(strings.Fields(f[1]), " ")
		if val == "" {
			continue
		}
		parts = append(parts, f[0]+": "+val)
	}
	return "[GUARDRAIL_DEBUG] " + strings.Join(parts, " | ")
}

func (s *Service) logCheck(c checkLine) {
	if s.logger == nil {
		return
	}
	l := s.logger.Named(logsink.DebugLoggerName)
	if !l.Core().Enabled(zapcore.DebugLevel) {
		return
	}
	l.Debug(formatCheckLine(c))
}

func (s *Service) logBatchCheck(checked string, data models.IngestDataBatch, source, server string, policies []types.Policy, r *mcp.ValidationResult, err error) {
	s.logCheck(checkLine{
		checked:  checked,
		method:   data.Method,
		path:     data.Path,
		server:   server,
		source:   source,
		account:  auth.AccountIDFromServiceToken(),
		policies: policyNames(policies),
		result:   r,
		err:      err,
	})
}

func checkLineFor(checked string, params *models.ValidateRequestParams, sessionID, requestID string, info *checkInfo, r *mcp.ValidationResult, activityID string, err error, took time.Duration) checkLine {
	return checkLine{
		checked:    checked,
		method:     params.Method,
		path:       params.Path,
		server:     info.server,
		source:     params.ContextSource,
		account:    params.AktoAccountID,
		requestID:  requestID,
		sessionID:  sessionID,
		policies:   info.policies,
		skipped:    info.skipped,
		result:     r,
		activityID: activityID,
		err:        err,
		took:       took,
	}
}
