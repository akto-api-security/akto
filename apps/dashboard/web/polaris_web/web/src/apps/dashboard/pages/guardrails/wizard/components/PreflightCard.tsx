interface Check {
  id: string;
  status: 'ok' | 'warn';
  title: string;
  detail: string;
}

interface PreflightCardProps {
  checks: Check[];
}

export default function PreflightCard({ checks }: PreflightCardProps) {
  if (!checks.length) return null;

  return (
    <div className="gw-preflight">
      <h2 className="gw-aside-heading">Pre-flight checks</h2>
      {checks.map((check) => (
        <div key={check.id} className="gw-preflight-row">
          <span className={`gw-preflight-mark ${check.status === 'ok' ? 'is-ok' : 'is-warn'}`}>
            {check.status === 'ok' ? '✓' : '!'}
          </span>
          <div className="gw-preflight-body">
            <span className="gw-preflight-title">{check.title}</span>
            <span className="gw-preflight-detail">{check.detail}</span>
          </div>
        </div>
      ))}
    </div>
  );
}
