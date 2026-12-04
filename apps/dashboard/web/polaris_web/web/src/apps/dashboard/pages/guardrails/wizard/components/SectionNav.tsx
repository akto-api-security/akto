import { Badge } from '@shopify/polaris';
import { NavGroup, NavItemState } from '../navGroups';

interface SectionNavProps {
  groups: NavGroup[];
  progressLabel: string;
  progressPct: number;
  progressComplete?: boolean;
  onSelect: (stepNumber: number) => void;
}

function markFor(state: NavItemState): string {
  if (state === 'done' || state === 'set') return '•';
  if (state === 'error') return '!';
  return '';
}

export default function SectionNav({
  groups,
  progressLabel,
  progressPct,
  progressComplete = false,
  onSelect,
}: SectionNavProps) {
  return (
    <nav aria-label="Policy sections">
      <div className="gw-progress-card">
        <div className="gw-progress-row">
          <strong>Setup progress</strong>
          <span>{progressLabel}</span>
        </div>
        <div className="gw-progress-track">
          <div
            className={`gw-progress-fill ${progressComplete ? 'is-complete' : ''}`}
            style={{ width: `${progressPct}%` }}
          />
        </div>
      </div>

      <div style={{ display: 'flex', flexDirection: 'column', gap: 18, marginTop: 18 }}>
        {groups.map((group) => (
          <div key={group.title} className="gw-nav-group">
            <div className="gw-nav-group-title">{group.title}</div>
            {group.items.map((item) => {
              const isCurrent = item.state === 'current';
              const className = [
                'guardrail-nav-item',
                isCurrent ? 'active' : '',
              ]
                .filter(Boolean)
                .join(' ');

              const indicatorClass =
                item.state === 'current'
                  ? 'current'
                  : item.state === 'error'
                    ? 'error'
                    : item.state === 'set' || item.state === 'done'
                      ? 'configured'
                      : 'pending';

              return (
                <button
                  key={item.id}
                  type="button"
                  className={className}
                  onClick={() => onSelect(item.number)}
                  aria-current={isCurrent ? 'step' : undefined}
                >
                  <span className={`step-indicator ${indicatorClass}`}>{markFor(item.state)}</span>
                  <span style={{ display: 'flex', flexDirection: 'column', minWidth: 0 }}>
                    <span className={`gw-nav-label ${isCurrent ? 'is-current' : ''}`}>
                      {item.label}
                      {item.beta ? (
                        <span style={{ marginLeft: 6, display: 'inline-flex', verticalAlign: 'middle' }}>
                          <Badge status="info">Beta</Badge>
                        </span>
                      ) : null}
                    </span>
                    {item.sub ? <span className="gw-nav-sub">{item.sub}</span> : null}
                  </span>
                </button>
              );
            })}
          </div>
        ))}
      </div>
    </nav>
  );
}
