interface Tip {
  section: string;
  label: string;
}

interface PolicyStrengthCardProps {
  score: number;
  label: string;
  lit: number;
  total: number;
  checklist: string[];
  tip: Tip | null;
}

function CheckIcon() {
  return (
    <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="#7CE0A8" strokeWidth="2.6" aria-hidden="true">
      <path d="m5 12 5 5 9-10" />
    </svg>
  );
}

export default function PolicyStrengthCard({
  score,
  label,
  lit,
  total,
  checklist,
  tip,
}: PolicyStrengthCardProps) {
  const segments = Math.max(total, 1);

  return (
    <div className="gw-strength-card">
      <div className="gw-strength-header">
        <span className="gw-strength-title">Policy strength</span>
        <span className="gw-strength-badge">{label}</span>
      </div>
      <div className="gw-strength-score">
        <span className="gw-strength-score-num">{score}</span>
        <span className="gw-strength-score-den">/ 100</span>
      </div>
      <div className="gw-strength-bars" aria-hidden="true">
        {Array.from({ length: segments }).map((_, i) => (
          <span
            key={i}
            className={`gw-strength-bar${i < lit ? ' is-lit' : ''}${i < lit && i >= Math.floor(lit * 0.6) ? ' is-mid' : ''}`}
          />
        ))}
      </div>
      {checklist.length > 0 ? (
        <div className="gw-strength-list">
          {checklist.map((line) => (
            <div key={line} className="gw-strength-item">
              <CheckIcon />
              {line}
            </div>
          ))}
        </div>
      ) : (
        <div className="gw-strength-empty">No protections on yet</div>
      )}
      {tip ? (
        <div className="gw-strength-tip">
          Tip: add <strong>{tip.section}</strong> to cover {tip.label}
        </div>
      ) : null}
    </div>
  );
}
