import { ReactNode } from 'react';

interface ToggleCardProps {
  enabled: boolean;
  onToggle: (next: boolean) => void;
  title: string;
  description: string;
  ariaLabel?: string;
  badge?: string | string[];
  recommended?: boolean;
  titleAddon?: ReactNode;
  children?: ReactNode;
  className?: string;
  disabled?: boolean;
}

export default function ToggleCard({
  enabled,
  onToggle,
  title,
  description,
  ariaLabel,
  badge,
  recommended = false,
  titleAddon,
  children,
  className = '',
  disabled = false,
}: ToggleCardProps) {
  const badges = Array.isArray(badge) ? badge : (badge ? [badge] : []);

  return (
    <section className={`gw-toggle-card ${enabled ? '' : 'is-off'} ${disabled ? 'is-disabled' : ''} ${className}`.trim()}>
      <div style={{ display: 'flex', gap: 14, alignItems: 'flex-start' }}>
        <button
          type="button"
          role="switch"
          aria-checked={enabled}
          aria-label={ariaLabel || title}
          className={`gw-switch ${enabled ? 'is-on' : ''} ${disabled ? 'is-disabled' : ''}`.trim()}
          onClick={() => {
            if (!disabled) onToggle(!enabled);
          }}
          disabled={disabled}
        >
          <span className="gw-switch-knob" />
        </button>
        <div style={{ flex: 1, minWidth: 0, display: 'flex', flexDirection: 'column', gap: 4 }}>
          <div style={{ display: 'flex', flexWrap: 'wrap', alignItems: 'center', gap: 8 }}>
            <h3 style={{ margin: 0, fontSize: 15.5, fontWeight: 600 }}>{title}</h3>
            {badges.map((b) => (
              <span key={b} className="gw-owasp-chip" style={{ padding: '2px 7px', borderRadius: 5 }}>{b}</span>
            ))}
            {recommended ? (
              <span className="gw-rec-pill is-accent" style={{ display: 'inline-flex', alignItems: 'center', gap: 4, padding: '2px 8px' }}>
                <svg width="11" height="11" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.4" strokeLinejoin="round" aria-hidden="true">
                  <path d="M12 3l1.8 4.7L18.5 9.5l-4.7 1.8L12 16l-1.8-4.7L5.5 9.5l4.7-1.8z" />
                </svg>
                Recommended
              </span>
            ) : null}
            {titleAddon}
          </div>
          <p style={{ margin: 0, fontSize: 13, color: 'var(--gw-muted)' }}>{description}</p>
        </div>
      </div>
      {enabled && children ? <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>{children}</div> : null}
    </section>
  );
}
