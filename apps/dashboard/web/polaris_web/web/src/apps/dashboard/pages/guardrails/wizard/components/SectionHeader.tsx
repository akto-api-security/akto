import { STEP_CONFIG } from '../../components/owaspConfig';

interface SectionHeaderProps {
  kicker?: string;
  title: string;
  description?: string;
  stepNumber?: number;
  owaspThreats?: Array<{ id: string; name: string }>;
}

export default function SectionHeader({
  kicker,
  title,
  description,
  stepNumber,
  owaspThreats,
}: SectionHeaderProps) {
  const threats =
    owaspThreats
    ?? (stepNumber != null
      ? STEP_CONFIG.find((s) => s.stepNumber === stepNumber)?.owaspThreats
      : undefined)
    ?? [];

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
      {kicker ? <div className="gw-step-kicker">{kicker}</div> : null}
      <h2 className="gw-step-title">{title}</h2>
      {description ? (
        <p className="gw-step-desc" style={{ margin: 0 }}>{description}</p>
      ) : null}
      {threats.length > 0 ? (
        <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>
          {threats.map((t) => (
            <span key={t.id} className="gw-owasp-chip">
              OWASP {t.id} · {t.name}
            </span>
          ))}
        </div>
      ) : null}
    </div>
  );
}
