import { HorizontalStack, Text, VerticalStack } from '@shopify/polaris';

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
      <VerticalStack gap="3">
        <Text as="p" variant="bodySm" color="text-inverse">
          Your threat coverage after this policy
        </Text>
        <HorizontalStack gap="3" blockAlign="center" wrap>
          <VerticalStack gap="0">
            <Text as="span" variant="bodySm" color="text-inverse">Now</Text>
            <Text as="span" variant="headingLg" color="text-inverse">{beforePct}</Text>
          </VerticalStack>
          <svg width="28" height="16" viewBox="0 0 28 16" fill="none" stroke="var(--gw-success-dark)" strokeWidth="2" aria-hidden="true">
            <path d="M1 8h24" />
            <path d="m19 2 6 6-6 6" />
          </svg>
          <VerticalStack gap="0">
            <Text as="span" variant="bodySm" color="text-inverse">After</Text>
            <Text as="span" variant="headingLg" color="text-inverse">{afterPct}</Text>
          </VerticalStack>
          {delta !== 0 ? (
            <Text as="span" variant="bodySm" fontWeight="semibold" color="text-inverse">
              {delta > 0 ? '+' : ''}{delta}
            </Text>
          ) : null}
        </HorizontalStack>
        <div className="gw-owasp-grid">
          {tiles.map((t) => {
            let cls = 'gw-owasp-tile';
            if (t.newly) cls += ' is-new';
            else if (t.after) cls += ' is-covered';
            else if (t.before) cls += ' is-partial';
            else cls += ' is-open';
            return (
              <div key={t.id} title={t.name} className={cls}>
                <Text as="span" variant="bodySm">{t.id}</Text>
              </div>
            );
          })}
        </div>
        <Text as="p" variant="bodySm" color="text-inverse">
          {newlyNames.length > 0
            ? `Closes ${newlyNames.join(newlyNames.length === 2 ? ' and ' : ', ')}${newlyCovered.length > 2 ? ` and ${newlyCovered.length - 2} more` : ''}.`
            : afterPct > beforePct
              ? 'Coverage improves once this policy is created.'
              : 'No new OWASP threats are covered by the current draft.'}
        </Text>
      </VerticalStack>
    </div>
  );
}
