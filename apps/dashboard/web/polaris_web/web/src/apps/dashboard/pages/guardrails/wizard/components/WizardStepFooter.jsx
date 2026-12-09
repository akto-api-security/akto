import { HorizontalStack } from '@shopify/polaris';

export default function WizardStepFooter({ left, right, wrap = true, rightGap = '2' }) {
    return (<HorizontalStack gap="2" align="space-between" blockAlign="center" wrap={wrap}>
      {left}
      <HorizontalStack gap={rightGap} blockAlign="center" wrap={wrap}>
        {right}
      </HorizontalStack>
    </HorizontalStack>);
}
