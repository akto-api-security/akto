interface SummaryRow {
  label: string;
  value: string;
}

interface DraftSummaryCardProps {
  rows: SummaryRow[];
}

export default function DraftSummaryCard({ rows }: DraftSummaryCardProps) {
  if (!rows.length) return null;

  return (
    <div className="gw-summary">
      <h2 className="gw-aside-heading">Summary</h2>
      <dl className="gw-summary-dl">
        {rows.map((row) => (
          <div key={row.label} className="gw-summary-row">
            <dt>{row.label}</dt>
            <dd>{row.value}</dd>
          </div>
        ))}
      </dl>
    </div>
  );
}
