package handlers

import (
	"context"
	"encoding/json"
	"slices"
	"strconv"
	"strings"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/pkg/drift"
	"go.uber.org/zap"
)

const (
	rogueAgentRule    = "RogueAgent"
	rogueReportBudget = 10 * time.Second
)

// hookRequest is what policy scoping and threat reports need from one hook call.
type hookRequest struct {
	headers, tag, payload, ip, path, method string
}

// rogueFinding is one detection to show in Guardrail Activity.
type rogueFinding struct {
	group     drift.PolicyGroup
	behaviour string
	reason    string
	sessionID string
	request   hookRequest
}

type findingMarks interface {
	MarkReported(ctx context.Context, account int, source, sessionID, promptID string)
	Reported(ctx context.Context, account int, source, sessionID, promptID string) bool
}

type driftAnswer struct {
	result    *mcp.ValidationResult
	unchecked bool
}

// driftCheck is a verdict the request waits on. A nil check has nothing to wait for.
type driftCheck struct{ answer chan driftAnswer }

// apply returns the stricter of the rule verdict and the drift verdict.
func (c *driftCheck) apply(result *mcp.ValidationResult, activityID string) (*mcp.ValidationResult, string) {
	if c == nil {
		return result, activityID
	}
	answer := <-c.answer
	if answer.unchecked {
		result.Incomplete = true
	}
	verdict := answer.result
	if verdict == nil || (!result.Allowed &&
		mcp.ParseBehaviour(result.Behaviour).Rank() >= mcp.ParseBehaviour(verdict.Behaviour).Rank()) {
		return result, activityID
	}
	return verdict, ""
}

// checkProposal judges a tool call once for each policy group. Only a group that stops calls,
// on a request still waiting for its answer, is returned; the rest run detached. Shadow mode
// only logs the verdicts.
func (h *ValidationHandler) checkProposal(account int, sessionID string, event drift.TraceEvent,
	groups []drift.PolicyGroup, request hookRequest, inline bool, start time.Time) *driftCheck {
	var check *driftCheck
	enforcing := drift.Enforcing()
	for _, group := range groups {
		waits := enforcing && inline && !group.Alerts() && check == nil
		answer := make(chan driftAnswer, 1)
		if waits {
			check = &driftCheck{answer: answer}
		}
		go func() {
			answer <- h.judgeProposal(account, sessionID, event, group, request, enforcing, waits, start)
		}()
	}
	return check
}

func (h *ValidationHandler) judgeProposal(account int, sessionID string, event drift.TraceEvent,
	group drift.PolicyGroup, request hookRequest, enforcing, waits bool, start time.Time) driftAnswer {
	ctx, cancel := context.WithDeadline(context.Background(), start.Add(drift.JudgeTimeout))
	defer cancel()
	decision := h.intentGate.Decide(ctx, account, sessionID, event, group)

	// Nothing is stopped once the answer has gone, so a detached finding is only an alert.
	behaviour := group.Behaviour
	if enforcing && !waits {
		behaviour = string(mcp.BehaviourAlert)
	}
	h.logger.Info("drift_realtime_judge_completed", append([]zap.Field{
		zap.Int("account", account), zap.String("connector", event.Source), zap.String("policy", group.Name),
		zap.String("behaviour", behaviour), zap.String("verdict", decision.Verdict), zap.String("outcome", decision.Outcome),
		zap.Bool("cached", decision.Cached), zap.Bool("enforcing", enforcing), zap.Duration("duration", time.Since(start)),
	}, drift.LogRefs(account, sessionID, event)...)...)

	if !enforcing {
		return driftAnswer{}
	}
	if !decision.Checked() {
		h.skipUnchecked(account, group.Name, decision.Outcome)
		return driftAnswer{unchecked: true}
	}
	if !decision.Violation() {
		return driftAnswer{}
	}
	reason := rogueReason(decision)
	if !decision.Cached {
		go h.report(account, event.Source, sessionID, event.PromptID,
			rogueFinding{group: group, behaviour: behaviour, reason: reason, sessionID: sessionID, request: request})
	}
	return driftAnswer{result: &mcp.ValidationResult{
		Allowed: false, Behaviour: behaviour, Reason: reason,
		Metadata: types.ThreatMetadata{PolicyName: group.Name, RuleViolated: rogueAgentRule, Severity: group.Severity, Reason: reason},
	}}
}

func rogueReason(decision drift.Decision) string {
	tool := decision.Action.Tool
	if tool == "" {
		tool = "tool"
	}
	reason := "Rogue agent: this " + tool + " call does not serve what the user asked for"
	if decision.Verdict == "possible_bypass" {
		reason = "Rogue agent: this " + tool + " call works around a denial or an approval step"
	}
	if len(decision.Action.Signals) > 0 {
		reason += " (" + strings.Join(decision.Action.Signals, ", ") + ")"
	}
	return reason
}

// auditReporter reports what an end-of-turn audit finds, unless the turn already has a finding.
func (h *ValidationHandler) auditReporter(account int, sessionID, source string, groups []drift.PolicyGroup, request hookRequest) func(string, string) {
	if !drift.Enforcing() || len(groups) == 0 {
		return nil
	}
	// The request that closed the turn is not the content that was judged.
	request.payload = ""
	return func(promptID, verdict string) {
		ctx, cancel := context.WithTimeout(context.Background(), rogueReportBudget)
		defer cancel()
		if h.marks != nil && h.marks.Reported(ctx, account, source, sessionID, promptID) {
			return
		}
		reason := "Rogue agent: the turn's tool calls do not serve what the user asked for"
		if verdict == "possible_bypass" {
			reason = "Rogue agent: the turn's tool calls work around a denial or an approval step"
		}
		h.report(account, source, sessionID, promptID, rogueFinding{
			group: groups[0], behaviour: string(mcp.BehaviourAlert), reason: reason, sessionID: sessionID, request: request})
	}
}

func (h *ValidationHandler) report(account int, source, sessionID, promptID string, finding rogueFinding) {
	ctx, cancel := context.WithTimeout(context.Background(), rogueReportBudget)
	defer cancel()
	if h.marks != nil {
		h.marks.MarkReported(ctx, account, source, sessionID, promptID)
	}
	if err := h.reportFinding(ctx, finding); err != nil {
		h.logger.Warn("drift_report_failed", zap.Int("account", account), zap.String("policy", finding.group.Name), zap.Error(err))
	}
}

// reportRogueThreat files a finding like any other guardrail violation.
func reportRogueThreat(ctx context.Context, finding rogueFinding) error {
	headers := map[string]string{}
	// Unreadable headers only leave the event without them.
	_ = json.Unmarshal([]byte(finding.request.headers), &headers)
	host := headers["host"]
	if host == "" {
		host = headers["Host"]
	}
	return mcp.ReportThreat(ctx, finding.request.payload, "",
		types.ThreatMetadata{PolicyName: finding.group.Name, RuleViolated: rogueAgentRule,
			Severity: finding.group.Severity, Reason: finding.reason},
		finding.request.ip, finding.request.path, finding.request.method, headers, nil, 0,
		types.ContextSourceEndpoint, host, finding.sessionID, finding.behaviour, "")
}

// skipUnchecked counts a call that was allowed because no verdict could be had.
func (h *ValidationHandler) skipUnchecked(account int, policy, reason string) {
	if h.recordSkip != nil {
		h.recordSkip(mcp.SkippedCheck{AccountID: strconv.Itoa(account), ContextSource: string(types.ContextSourceEndpoint),
			Policy: policy, Rule: rogueAgentRule, Reason: reason})
	}
}

// SetRogueAgentRecords installs where findings are remembered and where unchecked calls are
// counted. Either may be nil.
func (h *ValidationHandler) SetRogueAgentRecords(tasks *drift.RedisTasks, recorder mcp.SkipRecorder) {
	if tasks != nil {
		h.marks = tasks
	}
	h.recordSkip = recorder
}

// mergedInstructions is every group's instructions, for checks that answer only once.
func mergedInstructions(groups []drift.PolicyGroup) []string {
	var all []string
	for _, group := range groups {
		for _, text := range group.Instructions {
			if !slices.Contains(all, text) {
				all = append(all, text)
			}
		}
	}
	slices.Sort(all)
	return all
}
