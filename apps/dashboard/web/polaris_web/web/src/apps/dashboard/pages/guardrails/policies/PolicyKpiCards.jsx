import React from "react";
import { Link } from "react-router-dom";

function formatCount(n) {
  if (n == null || Number.isNaN(n)) return "—";
  return Number(n).toLocaleString();
}

export default function PolicyKpiCards({
  activeCount,
  totalCount,
  blocked7d,
  alerted7d,
  topPolicy,
  unprotected,
  metricsAvailable,
}) {
  const pct = totalCount > 0 ? Math.round((activeCount / totalCount) * 100) : 0;
  const unprotectedCount = unprotected?.count ?? 0;
  const unprotectedLabel = unprotected?.label || "agents";

  return (
    <section aria-label="Key metrics" className="gp-kpi-grid">
      <div className="gp-kpi-card">
        <div className="gp-kpi-label">Active policies</div>
        <div className="gp-kpi-value-row">
          <span className="gp-kpi-value">{activeCount}</span>
          <span className="gp-kpi-suffix">of {totalCount}</span>
        </div>
        <div className="gp-kpi-bar" aria-hidden="true">
          <span style={{ width: `${pct}%` }} />
        </div>
      </div>

      <div className="gp-kpi-card">
        <div className="gp-kpi-label">Blocked · 7d</div>
        <div className="gp-kpi-value-row">
          <span className="gp-kpi-value">
            {metricsAvailable ? formatCount(blocked7d) : "—"}
          </span>
          {metricsAvailable && alerted7d > 0 ? (
            <span className="gp-kpi-suffix">+ {formatCount(alerted7d)} alerted</span>
          ) : null}
        </div>
        <div className="gp-kpi-meta">
          {metricsAvailable && topPolicy?.name
            ? `Top: ${topPolicy.name} (${formatCount(topPolicy.count)})`
            : metricsAvailable
              ? "No policy violations in this window"
              : "Metrics unavailable"}
        </div>
      </div>

      <div className="gp-kpi-card">
        <div className="gp-kpi-label">Unprotected assets</div>
        <div className="gp-kpi-value-row">
          <span className={`gp-kpi-value${unprotectedCount > 0 ? " danger" : ""}`}>
            {unprotectedCount} {unprotectedLabel}
          </span>
        </div>
        <div className="gp-kpi-meta">
          {unprotectedCount > 0
            ? (
              <>
                No active policy targets them yet ·{" "}
                <Link to="/dashboard/observe/agentic-assets">View</Link>
              </>
            )
            : "All discovered agents are in scope of an active policy"}
        </div>
      </div>
    </section>
  );
}
