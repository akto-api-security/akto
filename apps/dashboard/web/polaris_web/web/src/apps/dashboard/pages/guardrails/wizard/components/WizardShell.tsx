import { ReactNode, useEffect } from 'react';
import { Button, HorizontalStack, Text, VerticalStack } from '@shopify/polaris';
import { CancelMajor } from '@shopify/polaris-icons';
import NewLayoutTooltip from '@/apps/dashboard/pages/observe/agentic/NewLayoutTooltip';
import SectionNav from './SectionNav';
import { NavGroup } from '../navGroups';
import '../wizard.css';
import '../../components/createGuardrailPage.css';

interface WizardShellProps {
  title: string;
  subtitle?: string;
  groups: NavGroup[];
  progressLabel: string;
  progressPct: number;
  progressComplete?: boolean;
  onSelectStep: (stepNumber: number) => void;
  main: ReactNode;
  aside: ReactNode;
  footer?: ReactNode;
  onClose?: () => void;
  oldLayout?: boolean;
  onOldLayoutChange?: (checked: boolean) => void;
}

function ShieldIcon() {
  return (
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinejoin="round" aria-hidden="true">
      <path d="M12 3 4 6v6c0 5 3.4 8.3 8 9 4.6-.7 8-4 8-9V6z" />
    </svg>
  );
}

export default function WizardShell({
  title,
  subtitle,
  groups,
  progressLabel,
  progressPct,
  progressComplete,
  onSelectStep,
  main,
  aside,
  footer,
  onClose,
  oldLayout = false,
  onOldLayoutChange,
}: WizardShellProps) {
  useEffect(() => {
    document.body.classList.add('guardrail-page-open');
    return () => document.body.classList.remove('guardrail-page-open');
  }, []);

  return (
    <div className="guardrail-page-wrapper gw-wizard">
      <div className="guardrail-page-header">
        <HorizontalStack gap="3" blockAlign="center">
          <span className="gw-header-icon">
            <ShieldIcon />
          </span>
          <VerticalStack gap="0">
            <Text as="h1" variant="headingMd" fontWeight="semibold">{title}</Text>
            {subtitle ? (
              <Text as="p" variant="bodySm" color="subdued">{subtitle}</Text>
            ) : null}
          </VerticalStack>
        </HorizontalStack>
        <HorizontalStack gap="4" blockAlign="center">
          {onOldLayoutChange ? (
            <NewLayoutTooltip
              invert
              checked={!oldLayout}
              onChange={(isNew) => onOldLayoutChange(!isNew)}
            />
          ) : null}
          <Button
            plain
            icon={CancelMajor}
            accessibilityLabel="Close"
            onClick={onClose}
          />
        </HorizontalStack>
      </div>

      <div className="guardrail-page-container">
        <div className="guardrail-sidebar">
          <SectionNav
            groups={groups}
            progressLabel={progressLabel}
            progressPct={progressPct}
            progressComplete={progressComplete}
            onSelect={onSelectStep}
          />
        </div>

        <div className="guardrail-content">
          <div className="guardrail-content-inner">{main}</div>
          {footer ? <div className="guardrail-content-footer">{footer}</div> : null}
        </div>

        <aside className="guardrail-playground" aria-label="Policy preview and playground">
          {aside}
        </aside>
      </div>
    </div>
  );
}
