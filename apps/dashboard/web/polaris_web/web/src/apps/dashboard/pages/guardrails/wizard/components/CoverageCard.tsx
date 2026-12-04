interface Tile {
  id: string;
  name: string;
  before: boolean;
  after: boolean;
  newly: boolean;
}

interface CoverageCardProps {
  beforePct: number;
  afterPct: number;
  delta: number;
  tiles: Tile[];
  newlyCovered: string[];
}

export default function CoverageCard({
  beforePct,
  afterPct,
  delta,
  tiles,
  newlyCovered,
}: CoverageCardProps) {
  const newlyNames = tiles
    .filter((t) => newlyCovered.includes(t.id))
    .map((t) => `${t.id} ${t.name}`)
    .slice(0, 2);

  return (
    <div className="gw-coverage-card">
      <span className="gw-coverage-label">Your threat coverage after this policy</span>
      <div className="gw-coverage-scores">
        <div className="gw-coverage-score">
          <span className="gw-coverage-score-label">Now</span>
          <span className="gw-coverage-score-value is-muted">{beforePct}</span>
        </div>
        <svg width="28" height="16" viewBox="0 0 28 16" fill="none" stroke="var(--gw-success-dark)" strokeWidth="2" aria-hidden="true">
          <path d="M1 8h24" />
          <path d="m19 2 6 6-6 6" />
        </svg>
        <div className="gw-coverage-score">
          <span className="gw-coverage-score-label is-after">After</span>
          <span className="gw-coverage-score-value">{afterPct}</span>
        </div>
        {delta !== 0 ? (
          <span className={`gw-coverage-delta ${delta > 0 ? 'is-up' : 'is-down'}`}>
            {delta > 0 ? '+' : ''}{delta}
          </span>
        ) : null}
      </div>
      <div className="gw-owasp-grid">
        {tiles.map((t) => {
          let cls = 'gw-owasp-tile';
          if (t.newly) cls += ' is-new';
          else if (t.after) cls += ' is-covered';
          else if (t.before) cls += ' is-partial';
          else cls += ' is-open';
          return (
            <div key={t.id} title={t.name} className={cls}>
              {t.id}
            </div>
          );
        })}
      </div>
      {newlyNames.length > 0 ? (
        <div className="gw-coverage-tip">
          Closes{' '}
          {newlyNames.map((name, i) => (
            <span key={name}>
              {i > 0 ? (i === newlyNames.length - 1 ? ' and ' : ', ') : null}
              <strong style={{ color: '#FFFFFF' }}>{name}</strong>
            </span>
          ))}
          {newlyCovered.length > 2 ? ` and ${newlyCovered.length - 2} more` : ''}.
        </div>
      ) : (
        <div className="gw-coverage-tip">
          {afterPct > beforePct
            ? 'Coverage improves once this policy is created.'
            : 'No new OWASP threats are covered by the current draft.'}
        </div>
      )}
    </div>
  );
}
