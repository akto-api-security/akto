import { HorizontalStack, Text, VerticalStack } from '@shopify/polaris';
import GuardrailTag from '../../components/GuardrailTag';
import { STEP_CONFIG } from '../../components/owaspConfig';
export default function SectionHeader({ kicker, title, description, stepNumber, owaspThreats, }) {
    const threats = owaspThreats
        ?? (stepNumber != null
            ? STEP_CONFIG.find((s) => s.stepNumber === stepNumber)?.owaspThreats
            : undefined)
        ?? [];
    return (<VerticalStack gap="2">
      {kicker ? (<Text as="p" variant="bodySm" color="subdued">{kicker}</Text>) : null}
      <Text as="h2" variant="headingLg">{title}</Text>
      {description ? (<Text as="p" variant="bodyMd" color="subdued">{description}</Text>) : null}
      {threats.length > 0 ? (<HorizontalStack gap="1" wrap>
          {threats.map((t) => (<GuardrailTag key={t.id}>OWASP {t.id} · {t.name}</GuardrailTag>))}
        </HorizontalStack>) : null}
    </VerticalStack>);
}
