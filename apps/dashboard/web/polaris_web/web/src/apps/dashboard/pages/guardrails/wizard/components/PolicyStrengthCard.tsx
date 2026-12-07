import { Badge, HorizontalStack, Text, VerticalStack } from '@shopify/polaris';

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

function strengthBadgeStatus(label: string) {
  const value = String(label || '').toLowerCase();
  if (value.includes('strong')) return 'success';
  if (value.includes('weak')) return 'critical';
  return 'attention';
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
      <VerticalStack gap="3">
        <HorizontalStack align="space-between" blockAlign="center">
          <Text as="h2" variant="headingSm" color="text-inverse">Policy strength</Text>
          <Badge status={strengthBadgeStatus(label)}>{label}</Badge>
        </HorizontalStack>
        <HorizontalStack gap="1" blockAlign="baseline">
          <Text as="span" variant="heading2xl" color="text-inverse">{score}</Text>
          <Text as="span" variant="bodySm" color="text-inverse">/ 100</Text>
        </HorizontalStack>
        <div className="gw-strength-bars" aria-hidden="true">
          {Array.from({ length: segments }).map((_, i) => (
            <span
              key={i}
              className={`gw-strength-bar${i < lit ? ' is-lit' : ''}${i < lit && i >= Math.floor(lit * 0.6) ? ' is-mid' : ''}`}
            />
          ))}
        </div>
        {checklist.length > 0 ? (
          <VerticalStack gap="1">
            {checklist.map((line) => (
              <HorizontalStack key={line} gap="2" blockAlign="center" wrap={false}>
                <CheckIcon />
                <Text as="span" variant="bodySm" color="text-inverse">{line}</Text>
              </HorizontalStack>
            ))}
          </VerticalStack>
        ) : (
          <Text as="p" variant="bodySm" color="text-inverse">No protections on yet</Text>
        )}
        {tip ? (
          <Text as="p" variant="bodySm" color="text-inverse">
            {`Tip: add ${tip.section} to cover ${tip.label}`}
          </Text>
        ) : null}
      </VerticalStack>
    </div>
  );
}
