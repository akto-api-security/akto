import ToggleCard from '../components/ToggleCard';
import SectionHeader from '../components/SectionHeader';
import {
  ANOMALY_CATEGORIES,
  AnomalyLimitsFields,
} from '../../components/steps/AnomalyDetectionStep';
import { RULE_OWASP_THREATS } from '../../components/owaspConfig';

interface AnomalySectionProps {
  enableAnomalyDetection: boolean;
  setEnableAnomalyDetection: (v: boolean) => void;
  anomalyToolCallLimit: number | null;
  setAnomalyToolCallLimit: (v: number | null) => void;
  anomalyErrorLimit: number | null;
  setAnomalyErrorLimit: (v: number | null) => void;
}

const badgeIds = (threats?: Array<{ id: string }>) => (threats || []).map((t) => t.id);

export default function AnomalySection({
  enableAnomalyDetection,
  setEnableAnomalyDetection,
  anomalyToolCallLimit,
  setAnomalyToolCallLimit,
  anomalyErrorLimit,
  setAnomalyErrorLimit,
}: AnomalySectionProps) {
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <SectionHeader
        kicker="Agent controls"
        title="Anomaly detection"
        description="Configure anomaly detection rules to identify unusual patterns in agent behavior, tool usage, and system metrics."
        stepNumber={8}
      />

      {ANOMALY_CATEGORIES.map((category) => {
        if (category === 'Statistical Anomalies') {
          return (
            <ToggleCard
              key={category}
              enabled={enableAnomalyDetection}
              onToggle={setEnableAnomalyDetection}
              title={category}
              description="Detect and alert on abnormal tool call counts and error counts per session."
              badge={badgeIds(RULE_OWASP_THREATS.anomaly)}
            >
              <AnomalyLimitsFields
                anomalyToolCallLimit={anomalyToolCallLimit}
                setAnomalyToolCallLimit={setAnomalyToolCallLimit}
                anomalyErrorLimit={anomalyErrorLimit}
                setAnomalyErrorLimit={setAnomalyErrorLimit}
              />
            </ToggleCard>
          );
        }

        return (
          <ToggleCard
            key={category}
            enabled={false}
            onToggle={() => {}}
            title={category}
            description="Coming soon — this anomaly category is not yet available."
            disabled
          />
        );
      })}
    </div>
  );
}
