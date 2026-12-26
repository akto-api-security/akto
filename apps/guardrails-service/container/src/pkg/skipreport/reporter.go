// Package skipreport counts the guardrail checks that could not run and sends the counts to the threat
// backend once a minute.
package skipreport

import (
	"context"
	"errors"
	"net/http"
	"os"
	"sync"
	"time"

	"github.com/akto-api-security/akto-endpoint-shield/mcp"
	"github.com/akto-api-security/akto-endpoint-shield/mcp/types"
	"github.com/akto-api-security/guardrails-service/pkg/threatapi"
	"github.com/google/uuid"
	"go.uber.org/zap"
)

const (
	enabledEnv    = "GUARDRAILS_SKIP_REPORTING_ENABLED"
	flushInterval = time.Minute
	// maxRows bounds memory: one row per hour, product, policy, rule and reason.
	maxRows  = 5000
	maxBatch = 1000 // the backend's limit per request
	// keepFor is how long unsent counts wait for the backend to come back.
	keepFor = 3 * time.Hour
	// unsupportedLogEvery spaces out the log for a backend too old to take these counts.
	unsupportedLogEvery = time.Hour
)

// Enabled reports whether the operator turned skip reporting on. The gateway library reads the same
// variable to decide what counts as skipped.
func Enabled() bool { return os.Getenv(enabledEnv) == "true" }

// Sender delivers running totals; threatapi.Client is the real one.
type Sender interface {
	RecordSkippedChecks(ctx context.Context, instanceID string, checks []threatapi.SkippedCheck) error
}

type rowKey struct {
	hour                                int64
	contextSource, policy, rule, reason string
}

// Reporter holds this process's totals. Each send carries the total so far, so a resend is harmless.
type Reporter struct {
	sender     Sender
	logger     *zap.Logger
	account    string // for logs; the backend takes the account from the token
	instanceID string // new per process, so a restart does not overwrite earlier totals
	now        func() time.Time

	mu       sync.Mutex
	rows     map[rowKey]uint32
	overflow int

	unsupportedLogged time.Time
}

func New(sender Sender, logger *zap.Logger, account string) *Reporter {
	return &Reporter{
		sender:     sender,
		logger:     logger,
		account:    account,
		instanceID: uuid.NewString(),
		now:        time.Now,
		rows:       map[rowKey]uint32{},
	}
}

// Record is an mcp.SkipRecorder. It runs on the request path, so it only counts.
func (r *Reporter) Record(skip mcp.SkippedCheck) {
	contextSource := skip.ContextSource
	if contextSource == "" {
		// Threat events with no product are filed as agentic; counts must show up beside them.
		contextSource = string(types.ContextSourceAgentic)
	}

	r.mu.Lock()
	defer r.mu.Unlock()
	now := r.now().Unix()
	key := rowKey{now - now%3600, contextSource, skip.Policy, skip.Rule, skip.Reason}
	if _, known := r.rows[key]; !known && len(r.rows) >= maxRows {
		r.overflow++
		return
	}
	r.rows[key]++
}

// Run sends the totals every minute until ctx ends, starting at once so the backend hears from us early.
func (r *Reporter) Run(ctx context.Context) {
	r.logger.Info("[SkippedChecks] reporting on", zap.String("account", r.account), zap.String("instance", r.instanceID))
	ticker := time.NewTicker(flushInterval)
	defer ticker.Stop()
	for {
		r.flush(ctx)
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
	}
}

// flush sends every row, and an empty request when there are none. Rows of a finished hour are dropped
// once sent; the current hour's are kept, since they are still growing.
func (r *Reporter) flush(ctx context.Context) {
	start := r.now()
	keys, checks, currentHour := r.snapshot(start)

	for from := 0; from == 0 || from < len(checks); from += maxBatch {
		to := min(from+maxBatch, len(checks))
		if err := r.sender.RecordSkippedChecks(ctx, r.instanceID, checks[from:to]); err != nil {
			r.logFailure(err, len(checks)-from, start)
			return
		}
		r.dropFinished(keys[from:to], currentHour)
	}

	if len(checks) > 0 {
		var total uint64
		for _, check := range checks {
			total += uint64(check.Count)
		}
		r.logger.Info("[SkippedChecks] flush ok", zap.String("account", r.account), zap.Int("rows", len(checks)),
			zap.Uint64("total", total), zap.Duration("duration", r.now().Sub(start)))
	}
}

// snapshot copies the rows to send, after dropping those that waited too long. Once it returns, no row of
// an hour before currentHour can change, because Record reads the clock under the same lock.
func (r *Reporter) snapshot(now time.Time) (keys []rowKey, checks []threatapi.SkippedCheck, currentHour int64) {
	r.mu.Lock()
	defer r.mu.Unlock()

	currentHour = now.Unix() - now.Unix()%3600
	oldest := now.Add(-keepFor).Unix()
	checks = []threatapi.SkippedCheck{} // sent as [], not null
	var expired, lost int
	for key, count := range r.rows {
		if key.hour+3600 <= oldest {
			expired++
			lost += int(count)
			delete(r.rows, key)
			continue
		}
		keys = append(keys, key)
		checks = append(checks, threatapi.SkippedCheck{
			HourStart: key.hour, ContextSource: key.contextSource, Policy: key.policy,
			Rule: key.rule, Reason: key.reason, Count: count,
		})
	}
	if expired > 0 || r.overflow > 0 {
		r.logger.Warn("[SkippedChecks] counts lost", zap.String("account", r.account),
			zap.Int("expiredRows", expired), zap.Int("expiredChecks", lost), zap.Int("checksOverRowLimit", r.overflow))
		r.overflow = 0
	}
	return keys, checks, currentHour
}

func (r *Reporter) dropFinished(sent []rowKey, currentHour int64) {
	r.mu.Lock()
	defer r.mu.Unlock()
	for _, key := range sent {
		if key.hour < currentHour {
			delete(r.rows, key)
		}
	}
}

func (r *Reporter) logFailure(err error, unsent int, start time.Time) {
	var status *threatapi.StatusError
	if errors.As(err, &status) && status.Status == http.StatusNotFound {
		if start.Sub(r.unsupportedLogged) < unsupportedLogEvery {
			return
		}
		r.unsupportedLogged = start
	}
	r.logger.Warn("[SkippedChecks] flush failed", zap.String("account", r.account), zap.Int("unsentRows", unsent),
		zap.Duration("duration", r.now().Sub(start)), zap.Error(err))
}
