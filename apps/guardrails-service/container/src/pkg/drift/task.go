package drift

import (
	"context"
	"errors"
	"strings"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"go.uber.org/zap"
)

const taskCaptureTimeout = 8 * time.Second

type taskCaptureStore interface {
	admitTask(context.Context, int) (bool, error)
	admitReply(context.Context, int) (bool, error)
	save(context.Context, int, string, TraceEvent, string, bool) (string, error)
}

type TaskCapture struct {
	store      taskCaptureStore
	slots      chan struct{}
	replySlots chan struct{}
	logger     *zap.Logger
	redact     func(context.Context, string) mcp.DisplayRedaction
}

func NewTaskCapture(store *RedisTasks, logger *zap.Logger) *TaskCapture {
	if store == nil {
		return nil
	}
	return &TaskCapture{
		store: store, slots: make(chan struct{}, 2), replySlots: make(chan struct{}, 2), logger: logger,
		redact: strictTaskRedactor(mcp.NewScannerClient().ScanSingle, mcp.RedactForDisplay),
	}
}

func strictTaskRedactor(
	scan func(context.Context, string, mcp.ScannerInfo) (*mcp.ScanResult, error),
	scrub func(context.Context, string) mcp.DisplayRedaction,
) func(context.Context, string) mcp.DisplayRedaction {
	return func(ctx context.Context, text string) mcp.DisplayRedaction {
		// Agent-guard can return original text with HTTP 200 and details.error.
		// Confirm success before using the display helper's secret scrub.
		result, err := scan(ctx, text, mcp.ScannerInfo{ScannerName: "Anonymize", ScannerType: mcp.ScannerTypePrompt})
		if err != nil || result == nil || result.SanitizedText == "" {
			return mcp.DisplayRedaction{Basic: true}
		}
		if _, failed := result.Details["error"]; failed {
			return mcp.DisplayRedaction{Basic: true}
		}
		if _, ok := result.Details["entities_found"].([]any); !ok {
			return mcp.DisplayRedaction{Basic: true}
		}
		return scrub(ctx, result.SanitizedText)
	}
}

// Submit captures a correlated prompt or stop reply off the hook path.
func (c *TaskCapture) Submit(account int, sessionID string, event TraceEvent) string {
	if c == nil {
		return "disabled"
	}
	if (event.Kind != PromptSubmitted && event.Kind != TraceStopped) || stateKey(account, event.Source, sessionID) == "" ||
		identifier(event.PromptID) == "" || event.EventTimeMS <= 0 {
		return "invalid_anchor"
	}
	text, _, limit := captureText(event)
	if strings.TrimSpace(text) == "" || len(text) > limit {
		return "text_unavailable"
	}
	slots := c.slots
	if event.Kind == TraceStopped {
		slots = c.replySlots
	}
	select {
	case slots <- struct{}{}:
	default:
		return "busy"
	}
	go func() {
		defer func() { <-slots }()
		ctx, cancel := context.WithTimeout(context.Background(), taskCaptureTimeout)
		defer cancel()
		start := time.Now()
		log := c.logger.With(zap.Int("account", account), zap.String("connector", event.Source), zap.String("kind", string(event.Kind)))
		log.Info("drift_task_capture_started")
		outcome := c.capture(ctx, account, sessionID, event)
		log.Info("drift_task_capture_completed", zap.String("outcome", outcome), zap.Duration("duration", time.Since(start)))
	}()
	return "submitted"
}

func (c *TaskCapture) capture(ctx context.Context, account int, sessionID string, event TraceEvent) string {
	admit := c.store.admitTask
	if event.Kind == TraceStopped {
		admit = c.store.admitReply
	}
	allowed, err := admit(ctx, account)
	if err != nil || ctx.Err() != nil {
		return driftJobFailure(ctx, "rate_store_error")
	}
	if !allowed {
		return "rate_limited"
	}
	text, truncated, limit := captureText(event)
	task := c.redact(ctx, text)
	if ctx.Err() != nil || task.Basic || strings.TrimSpace(task.Text) == "" || len(task.Text) > 4*limit {
		return driftJobFailure(ctx, "task_redaction_unavailable")
	}
	status, err := c.store.save(ctx, account, sessionID, event, clipUTF8(task.Text, limit), truncated || len(task.Text) > limit)
	if err != nil || ctx.Err() != nil {
		return driftJobFailure(ctx, "task_store_error")
	}
	return status
}

func captureText(event TraceEvent) (string, bool, int) {
	if event.Kind == TraceStopped {
		return event.Reply, event.ReplyTruncated, maxReplyBytes
	}
	return event.Prompt, event.PromptTruncated, maxAnchorBytes
}

func driftJobFailure(ctx context.Context, fallback string) string {
	if errors.Is(ctx.Err(), context.DeadlineExceeded) {
		return "timeout"
	}
	if errors.Is(ctx.Err(), context.Canceled) {
		return "canceled"
	}
	return fallback
}
