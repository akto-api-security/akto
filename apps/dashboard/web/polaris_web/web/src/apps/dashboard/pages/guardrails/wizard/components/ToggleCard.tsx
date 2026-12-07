import { ReactNode } from 'react';
import {
  Badge,
  Box,
  Card,
  HorizontalStack,
  Text,
  VerticalStack,
} from '@shopify/polaris';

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
    <div className={`gw-toggle-card-wrap ${enabled ? '' : 'is-off'} ${disabled ? 'is-disabled' : ''} ${className}`.trim()}>
      <Card padding="0">
        <Box paddingInlineStart="5" paddingInlineEnd="5" paddingBlockStart="4" paddingBlockEnd="4">
          <VerticalStack gap="3">
            <HorizontalStack gap="3" blockAlign="start" wrap={false}>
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
              <Box minWidth="0" width="100%">
                <VerticalStack gap="1">
                  <HorizontalStack gap="2" blockAlign="center" wrap>
                    <Text as="h3" variant="headingSm">{title}</Text>
                    {badges.map((b) => (
                      <Badge key={b}>{b}</Badge>
                    ))}
                    {recommended ? <Badge status="success">Recommended</Badge> : null}
                    {titleAddon}
                  </HorizontalStack>
                  <Text as="p" variant="bodyMd" color="subdued">{description}</Text>
                </VerticalStack>
              </Box>
            </HorizontalStack>
            {enabled && children ? (
              <VerticalStack gap="3">{children}</VerticalStack>
            ) : null}
          </VerticalStack>
        </Box>
      </Card>
    </div>
  );
}
