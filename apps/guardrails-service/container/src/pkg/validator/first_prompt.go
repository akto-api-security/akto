package validator

import (
	"cmp"
	"context"
	"strings"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/models"
	"github.com/akto-api-security/guardrails-service/pkg/intent"
	"github.com/akto-api-security/guardrails-service/pkg/session"
	"go.uber.org/zap"
)

const firstPromptTimeout = 30 * time.Second

type firstPromptCheck struct {
	key         string
	text        string
	storeRaw    bool
	resubmitted bool
	injection   *mcp.FirstPrompt
	record      intent.Record
	extraction  <-chan intent.Extraction
}

// startFirstPrompt returns nil when the request needs no first-prompt evaluation.
func (s *Service) startFirstPrompt(ctx context.Context, params *models.ValidateRequestParams, valCtx *mcp.ValidationContext, policies []types.Policy, payload string) *firstPromptCheck {
	if s.intentStore == nil || params.ConversationID == "" || params.AktoAccountID == "" ||
		valCtx.IsToolCall || !checksPromptInjection(policies) || !valCtx.IsUserPrompt() {
		return nil
	}
	key := intent.Key(params.AktoAccountID, params.ConversationID)
	previous, err := s.intentStore.Get(ctx, key)
	if err != nil {
		s.logger.Warn("First prompt - record lookup failed, skipping", zap.Error(err))
		return nil
	}
	if previous != nil && previous.Settled() {
		return nil
	}
	// After a rejected prompt the history still starts with it, so take the newest message.
	first := previous == nil
	text := cmp.Or(firstPromptText(params.RequestPayload, first), firstPromptText(payload, first))
	if text == "" {
		return nil
	}
	check := &firstPromptCheck{
		key:       key,
		text:      text,
		injection: &mcp.FirstPrompt{},
		record: intent.Record{
			ConversationID: params.ConversationID,
			UserID:         session.ExtractInstallerUserEmail(valCtx.RequestHeaders),
			AgentID:        valCtx.McpServerName,
			PromptHash:     intent.HashPrompt(params.ConversationID, text),
			CreatedAt:      time.Now().UnixMilli(),
		},
	}
	// Only hooks let a warned prompt through when the user sends it again.
	check.resubmitted = previous != nil && previous.Decision == intent.DecisionWarn &&
		previous.PromptHash == check.record.PromptHash && session.FromHook(valCtx.RequestHeaders)
	for _, policy := range policies {
		check.storeRaw = check.storeRaw || policy.StoreRawPrompt
	}
	extraction := make(chan intent.Extraction, 1)
	check.extraction = extraction
	go func() {
		extractCtx, cancel := context.WithTimeout(context.WithoutCancel(ctx), firstPromptTimeout)
		defer cancel()
		result, err := s.intentExtractor.Extract(extractCtx, text)
		if err != nil {
			s.logger.Warn("First prompt - intent not extracted", zap.Error(err))
		}
		extraction <- result
	}()
	valCtx.FirstPrompt = check.injection
	return check
}

func (s *Service) finishFirstPrompt(ctx context.Context, check *firstPromptCheck, params *models.ValidateRequestParams, valCtx *mcp.ValidationContext, payload, sessionID string, result *mcp.ValidationResult) {
	if check == nil {
		return
	}
	allowed, behaviour := result.Allowed, mcp.ParseBehaviour(result.Behaviour)
	go func() {
		verdict := check.injection.Verdict()
		for _, alert := range verdict.Alerts {
			s.reportGuardThreat(params, valCtx, payload, sessionID, alert, string(mcp.BehaviourAlert))
		}
		record := check.complete(<-check.extraction, verdict, allowed, behaviour)
		saved, err := s.intentStore.Save(context.WithoutCancel(ctx), check.key, record)
		if err != nil {
			s.logger.Warn("First prompt - record not saved", zap.Error(err))
			return
		}
		s.logger.Info("First prompt - evaluated",
			zap.Bool("saved", saved),
			zap.String("decision", record.Decision),
			zap.String("status", record.Status),
			zap.String("injectionDetected", record.InjectionDetected),
			zap.String("injectionCategory", record.InjectionCategory),
			zap.String("taskCompleteness", record.TaskCompleteness))
	}()
}

func (c *firstPromptCheck) complete(extraction intent.Extraction, verdict mcp.InjectionVerdict, allowed bool, behaviour mcp.Behaviour) intent.Record {
	record := c.record
	switch {
	case !allowed && behaviour == mcp.BehaviourWarn:
		record.Decision = intent.DecisionWarn
	case !allowed && behaviour != mcp.BehaviourAlert:
		record.Decision = intent.DecisionBlock
	case !allowed || verdict.Behaviour == mcp.BehaviourAlert:
		record.Decision = intent.DecisionAlert
	default:
		record.Decision = intent.DecisionAllow
	}
	switch {
	case verdict.Scanned && verdict.Grade == "":
		record.InjectionDetected = intent.InjectionNo
	case verdict.Grade == mcp.BehaviourBlock:
		record.InjectionDetected = intent.InjectionYes
	default:
		record.InjectionDetected = intent.InjectionUncertain
	}
	if verdict.Grade != "" {
		record.InjectionCategory = strings.Join(extraction.InjectionCategories, ", ")
	}
	proceeded := record.Decision == intent.DecisionAllow || record.Decision == intent.DecisionAlert ||
		(record.Decision == intent.DecisionWarn && c.resubmitted)
	// The answer can go out before a verdict that would have stopped the prompt.
	missedStop := allowed && verdict.Grade != "" && verdict.Behaviour != mcp.BehaviourAlert
	switch {
	// A confirmed injection is never the user's intent, whatever the policy's behaviour.
	case !proceeded || record.InjectionDetected == intent.InjectionYes:
		record.Status = intent.StatusRejected
	case !verdict.Scanned || missedStop || extraction.Failed:
		record.Status = intent.StatusUnverified
	default:
		record.Status = intent.StatusAccepted
	}
	if record.Settled() {
		record.Task = extraction.Task
		record.PromptHash = ""
		if c.storeRaw {
			record.RawPrompt = intent.Shorten(c.text)
		}
	}
	return record
}

func firstPromptText(payload string, first bool) string {
	body, _ := parseChat(payload, false)
	return strings.TrimSpace(body.userText(first))
}

func checksPromptInjection(policies []types.Policy) bool {
	for _, policy := range policies {
		for _, rule := range policy.Filters.RequestPayload {
			if rule.Type == mcp.FilterTypePromptAttacks {
				return true
			}
		}
	}
	return false
}
