import { Badge, Box, HorizontalStack, Text, VerticalStack, } from '@shopify/polaris';
import GuardrailSwitch from '../../components/GuardrailSwitch';
import GuardrailTag from '../../components/GuardrailTag';
// A compact bordered row: switch + title/description, with `children` revealed while enabled.
// `enabledColor` is any CSS colour for the switch's on-state (defaults to the wizard accent).
export default function ToggleCard({ enabled, onToggle, title, description, ariaLabel, badge, recommended = false, titleAddon, children, disabled = false, enabledColor, }) {
    const badges = Array.isArray(badge) ? badge : (badge ? [badge] : []);
    return (<Box background="bg-surface" borderWidth="1" borderColor="border" borderRadius="2" padding="3" opacity={disabled ? '0.55' : undefined}>
      <VerticalStack gap="3">
        <HorizontalStack gap="3" blockAlign="start" wrap={false}>
          <GuardrailSwitch size="sm" checked={enabled} onChange={onToggle} disabled={disabled} ariaLabel={ariaLabel || title} tone="accent" onColor={enabledColor}/>
          <Box minWidth="0" width="100%">
            <VerticalStack gap="05">
              <HorizontalStack gap="2" blockAlign="center" wrap>
                <Text as="h3" variant="bodyMd" fontWeight="semibold">{title}</Text>
                {badges.map((b) => (<GuardrailTag key={b}>{b}</GuardrailTag>))}
                {recommended ? <Badge size="small" status="success">Recommended</Badge> : null}
                {titleAddon}
              </HorizontalStack>
              <Text as="p" variant="bodySm" color="subdued">{description}</Text>
            </VerticalStack>
          </Box>
        </HorizontalStack>
        {enabled && children ? (<VerticalStack gap="3">{children}</VerticalStack>) : null}
      </VerticalStack>
    </Box>);
}
