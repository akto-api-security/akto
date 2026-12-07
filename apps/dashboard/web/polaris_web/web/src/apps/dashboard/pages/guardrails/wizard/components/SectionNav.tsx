import { Badge, HorizontalStack, ProgressBar, Text, VerticalStack } from '@shopify/polaris';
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
      <VerticalStack gap="5">
        <div className="gw-progress-card">
          <HorizontalStack align="space-between" blockAlign="center">
            <Text as="span" variant="bodySm" fontWeight="semibold">Setup progress</Text>
            <Text as="span" variant="bodySm" color="subdued">{progressLabel}</Text>
          </HorizontalStack>
          <ProgressBar
            progress={progressPct}
            size="small"
            color={progressComplete ? 'success' : 'primary'}
          />
        </div>

        {groups.map((group) => (
          <div key={group.title} className="gw-nav-group">
            <Text as="p" variant="bodySm" color="subdued" fontWeight="semibold">
              {group.title}
            </Text>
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
                  <VerticalStack gap="0">
                    <HorizontalStack gap="1" blockAlign="center" wrap={false}>
                      <Text
                        as="span"
                        variant="bodyMd"
                        fontWeight={isCurrent ? 'semibold' : 'regular'}
                      >
                        {item.label}
                      </Text>
                      {item.beta ? <Badge status="info">Beta</Badge> : null}
                    </HorizontalStack>
                    {item.sub ? (
                      <Text as="span" variant="bodySm" color="subdued" truncate>
                        {item.sub}
                      </Text>
                    ) : null}
                  </VerticalStack>
                </button>
              );
            })}
          </div>
        ))}
      </VerticalStack>
    </nav>
  );
}
