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
	traceFlowRequest           = "request"
	traceFlowResponse          = "response"
	traceFlowRequestWithPolicy = "requestWithPolicy"
	traceFlowBatchRequest      = "batchRequest"
	traceFlowBatchResponse     = "batchResponse"

	decisionBlocked          = "BLOCKED"
	decisionModified         = "MODIFIED"
	decisionAllowed          = "ALLOWED"
	decisionAllowedUnchecked = "ALLOWED_UNCHECKED"
	decisionPendingApproval  = "PENDING_APPROVAL"
	decisionError            = "ERROR"
)

func (s *Service) trace(event string, kv ...any) {
	if s.logger == nil {
		return
	}
	l := s.logger.Named(logsink.TraceLoggerName)
	if !l.Core().Enabled(zapcore.DebugLevel) {
		return
	}
	l.Debug("[GUARDRAIL_TRACE] " + event + formatTraceKV(kv))
}

func formatTraceKV(kv []any) string {
	var b strings.Builder
	for i := 0; i+1 < len(kv); i += 2 {
		val := fmt.Sprint(kv[i+1])
		if val == "" {
			continue
		}
		if strings.ContainsAny(val, " \t\n\"=") {
			val = fmt.Sprintf("%q", val)
		}
		b.WriteString(" ")
		b.WriteString(fmt.Sprint(kv[i]))
		b.WriteString("=")
		b.WriteString(val)
	}
	return b.String()
}

func traceDecision(r *mcp.ValidationResult, activityID string, err error) string {
	switch {
	case err != nil || r == nil:
		return decisionError
	case activityID != "":
		return decisionPendingApproval
	case !r.Allowed:
		return decisionBlocked
	case r.Modified:
		return decisionModified
	case r.Incomplete:
		return decisionAllowedUnchecked
	default:
		return decisionAllowed
	}
}

func appendResultKV(kv []any, r *mcp.ValidationResult, err error) []any {
	if r != nil {
		kv = append(kv,
			"policy", r.Metadata.PolicyName,
			"rule", r.Metadata.RuleViolated,
			"reason", r.Metadata.Reason,
			"blockMessage", r.Reason,
			"behaviour", r.Behaviour,
			"severity", r.Metadata.Severity)
		if r.Metadata.RiskScore > 0 {
			kv = append(kv, "riskScore", r.Metadata.RiskScore)
		}
	}
	if err != nil {
		kv = append(kv, "error", err.Error())
	}
	return kv
}

func (s *Service) traceReceived(flow string, params *models.ValidateRequestParams, sessionID, requestID string) {
	s.trace("received",
		"flow", flow,
		"requestID", requestID,
		"sessionID", sessionID,
		"account", params.AktoAccountID,
		"contextSource", params.ContextSource,
		"method", params.Method,
		"path", params.Path,
		"policyName", params.PolicyName)
}

func (s *Service) tracePoliciesApplied(flow, sessionID, requestID, mcpServerName string, policies []types.Policy) {
	s.trace("policies applied",
		"flow", flow,
		"requestID", requestID,
		"sessionID", sessionID,
		"mcpServer", mcpServerName,
		"count", len(policies),
		"policies", strings.Join(policyNames(policies), ","))
}

func (s *Service) traceSkipped(flow, sessionID, requestID, why string) {
	s.trace("skipped",
		"flow", flow,
		"requestID", requestID,
		"sessionID", sessionID,
		"why", why)
}

func (s *Service) traceVerdict(flow, sessionID, requestID string, r *mcp.ValidationResult, activityID string, err error, latency time.Duration) {
	kv := []any{
		"flow", flow,
		"requestID", requestID,
		"sessionID", sessionID,
		"decision", traceDecision(r, activityID, err),
	}
	kv = appendResultKV(kv, r, err)
	kv = append(kv, "latencyMs", latency.Milliseconds())
	s.trace("verdict", kv...)
}

func (s *Service) traceBatchItemReceived(index int, data models.IngestDataBatch, contextSource, mcpServerName string, policies []types.Policy) {
	s.trace("received",
		"flow", "batch",
		"index", index,
		"account", auth.AccountIDFromServiceToken(),
		"contextSource", contextSource,
		"mcpServer", mcpServerName,
		"method", data.Method,
		"path", data.Path)
	s.trace("policies applied",
		"flow", "batch",
		"index", index,
		"mcpServer", mcpServerName,
		"count", len(policies),
		"policies", strings.Join(policyNames(policies), ","))
}

func (s *Service) traceBatchVerdict(flow string, index int, data models.IngestDataBatch, r *mcp.ValidationResult, err error) {
	kv := []any{
		"flow", flow,
		"index", index,
		"method", data.Method,
		"path", data.Path,
		"decision", traceDecision(r, "", err),
	}
	kv = appendResultKV(kv, r, err)
	s.trace("verdict", kv...)
}
