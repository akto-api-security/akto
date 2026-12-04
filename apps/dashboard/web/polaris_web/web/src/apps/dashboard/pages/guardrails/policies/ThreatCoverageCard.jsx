import React, { useMemo } from "react";

const STATUS_LABEL = {
  covered: "Covered",
  partial: "Partial",
  gap: "Gap",
};

const CIRCUMFERENCE = 2 * Math.PI * 54;

export default function ThreatCoverageCard({ coverage }) {
  const { covered = 0, partial = 0, gap = 0, score = 0, headline = "", tiles = [] } = coverage || {};

  const totalTiles = tiles.length || 10;
  const arcs = useMemo(() => {
    const coveredLen = (covered / totalTiles) * CIRCUMFERENCE;
    const partialLen = (partial / totalTiles) * CIRCUMFERENCE;
    return {
      coveredDash: `${coveredLen} ${CIRCUMFERENCE}`,
      partialDash: `${partialLen} ${CIRCUMFERENCE}`,
      partialOffset: -coveredLen,
    };
  }, [covered, partial, totalTiles]);

  return (
    <div className="gp-panel">
      <div className="gp-panel-header">
        <div>
          <h2 className="gp-panel-title">Threat coverage</h2>
          <p className="gp-panel-sub">
            Active policies mapped to the OWASP Top 10 for Agentic Applications
          </p>
        </div>
      </div>

      <div className="gp-coverage-body">
        <div className="gp-score-ring">
          <svg width="132" height="132" viewBox="0 0 132 132" role="img" aria-label={`Coverage score ${score} out of 100`}>
            <circle cx="66" cy="66" r="54" fill="none" stroke="#EFEDF4" strokeWidth="12" />
            <circle
              cx="66"
              cy="66"
              r="54"
              fill="none"
              stroke="#6B2BE8"
              strokeWidth="12"
              strokeLinecap="round"
              strokeDasharray={arcs.coveredDash}
              transform="rotate(-90 66 66)"
            />
            <circle
              cx="66"
              cy="66"
              r="54"
              fill="none"
              stroke="#C9B5F7"
              strokeWidth="12"
              strokeDasharray={arcs.partialDash}
              strokeDashoffset={arcs.partialOffset}
              transform="rotate(-90 66 66)"
            />
          </svg>
          <div className="gp-score-center">
            <span className="gp-score-num">{score}</span>
            <span className="gp-score-den">/ 100</span>
          </div>
        </div>

        <div className="gp-coverage-copy">
          <div className="gp-coverage-headline">{headline}</div>
          <p className="gp-panel-sub" style={{ margin: 0 }}>
            {covered} fully covered, {partial} partially, {gap} with no active policy.
          </p>
          <div className="gp-coverage-legend">
            <span className="gp-legend-item">
              <span className="gp-legend-swatch covered" /> Covered
            </span>
            <span className="gp-legend-item">
              <span className="gp-legend-swatch partial" /> Partial
            </span>
            <span className="gp-legend-item">
              <span className="gp-legend-swatch gap" /> Gap
            </span>
          </div>
        </div>
      </div>

      <div className="gp-asi-grid">
        {tiles.map((tile) => (
          <div
            key={tile.id}
            title={tile.name}
            className={`gp-asi-tile ${tile.status}`}
          >
            <div className="gp-asi-top">
              <span className="gp-asi-id">{tile.id}</span>
              <span className={`gp-asi-dot ${tile.status}`} />
            </div>
            <div className="gp-asi-name">{tile.name}</div>
            <div className="gp-asi-status">{STATUS_LABEL[tile.status] || tile.status}</div>
          </div>
        ))}
      </div>
    </div>
  );
}
