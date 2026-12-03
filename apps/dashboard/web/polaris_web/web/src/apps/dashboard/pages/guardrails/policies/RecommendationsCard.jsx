import React, { useMemo } from "react";
import { Link } from "react-router-dom";
import { buildCtaHref } from "@/apps/dashboard/pages/observe/agentic/insights/insightsHelpers";

function severityLabel(severity) {
  const s = String(severity || "").toUpperCase();
  if (s === "CRITICAL") return "Crit";
  if (s === "HIGH") return "High";
  if (s === "MEDIUM") return "Med";
  if (s === "LOW") return "Low";
  return s || "—";
}

function severityClass(severity) {
  return String(severity || "low").toLowerCase();
}

function relativeRefresh(ts) {
  if (!ts) return null;
  const mins = Math.max(0, Math.round((Date.now() / 1000 - ts) / 60));
  if (mins < 1) return "just now";
  if (mins < 60) return `${mins} min ago`;
  const hours = Math.round(mins / 60);
  if (hours < 24) return `${hours}h ago`;
  return `${Math.round(hours / 24)}d ago`;
}

function InsightSparkle() {
  return (
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinejoin="round" aria-hidden="true">
      <path d="M12 3l1.8 4.7L18.5 9.5l-4.7 1.8L12 16l-1.8-4.7L5.5 9.5l4.7-1.8z" />
      <path d="M19 15l.8 2.2L22 18l-2.2.8L19 21l-.8-2.2L16 18l2.2-.8z" />
    </svg>
  );
}

export default function RecommendationsCard({
  insights = [],
  refreshedAt,
  loading,
  granted,
  onPreview,
}) {
  const openInsights = useMemo(
    () => (insights || []).filter((i) => !i.disabled && String(i.status || "").toUpperCase() !== "RESOLVED"),
    [insights]
  );

  const refreshLabel = relativeRefresh(refreshedAt);

  if (!granted) {
    return (
      <div className="gp-panel">
        <div className="gp-panel-header">
          <div className="gp-recs-header-left">
            <span className="gp-recs-icon"><InsightSparkle /></span>
            <div>
              <h2 className="gp-panel-title">Atlas recommendations</h2>
              <p className="gp-panel-sub">Available with Atlas Insights</p>
            </div>
          </div>
        </div>
        <div className="gp-empty">Insights are not enabled for this account.</div>
      </div>
    );
  }

  return (
    <div className="gp-panel" style={{ gap: 14 }}>
      <div className="gp-panel-header">
        <div className="gp-recs-header-left">
          <span className="gp-recs-icon"><InsightSparkle /></span>
          <div>
            <h2 className="gp-panel-title">Atlas recommendations</h2>
            <p className="gp-panel-sub">
              Ranked by risk reduction
              {refreshLabel ? ` · refreshed ${refreshLabel}` : ""}
            </p>
          </div>
        </div>
        {openInsights.length > 0 ? (
          <span className="gp-recs-badge">{openInsights.length} open</span>
        ) : null}
      </div>

      {loading ? (
        <div className="gp-empty">Loading recommendations…</div>
      ) : openInsights.length === 0 ? (
        <div className="gp-empty">No open recommendations right now.</div>
      ) : (
        <div className="gp-recs-list">
          {openInsights.slice(0, 6).map((insight) => {
            const primaryCta = (insight.ctas || []).find((c) => c.primary) || (insight.ctas || [])[0];
            const href = buildCtaHref(primaryCta);
            const body = insight.headline || (insight.metrics && insight.metrics[0]?.formatted) || "";
            const tags = [];
            if (insight.category) tags.push(insight.category.replace(/_/g, " "));
            (insight.tags || []).slice(0, 2).forEach((t) => tags.push(t));
            const metricTag = insight.metrics?.[0]?.label;
            return (
              <div key={insight.insightId} className="gp-rec-row">
                <div className="gp-rec-inner">
                  <span className={`gp-sev-chip ${severityClass(insight.severity)}`}>
                    {severityLabel(insight.severity)}
                  </span>
                  <div className="gp-rec-body">
                    <div className="gp-rec-title">{insight.title}</div>
                    {body ? <div className="gp-rec-text">{body}</div> : null}
                    {(tags.length > 0 || metricTag) ? (
                      <div className="gp-rec-tags">
                        {tags.map((t) => (
                          <span key={t} className="gp-tag">{t}</span>
                        ))}
                        {metricTag ? <span className="gp-tag accent">{metricTag}</span> : null}
                      </div>
                    ) : null}
                  </div>
                  <div className="gp-rec-actions">
                    {primaryCta?.label && href ? (
                      <Link className="gp-rec-cta" to={href}>{primaryCta.label}</Link>
                    ) : primaryCta?.label ? (
                      <button
                        type="button"
                        className="gp-rec-cta"
                        onClick={() => onPreview?.(insight.insightId)}
                      >
                        {primaryCta.label}
                      </button>
                    ) : null}
                    <button
                      type="button"
                      className="gp-rec-preview"
                      onClick={() => onPreview?.(insight.insightId)}
                    >
                      Preview impact
                    </button>
                  </div>
                </div>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}
