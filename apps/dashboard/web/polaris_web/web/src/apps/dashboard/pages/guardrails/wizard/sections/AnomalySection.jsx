import ToggleCard from '../components/ToggleCard';
import { ANOMALY_CATEGORIES, AnomalyLimitsFields, } from '../../components/steps/AnomalyDetectionStep';
import { RULE_OWASP_THREATS, threatBadgeIds } from '../../components/owaspConfig';
import SectionLayout from './SectionLayout';
export default function AnomalySection({ enableAnomalyDetection, setEnableAnomalyDetection, anomalyToolCallLimit, setAnomalyToolCallLimit, anomalyErrorLimit, setAnomalyErrorLimit, }) {
    return (<SectionLayout kicker="Agent controls" title="Anomaly detection" description="Configure anomaly detection rules to identify unusual patterns in agent behavior, tool usage, and system metrics." stepNumber={8}>
      {ANOMALY_CATEGORIES.map((category) => {
            if (category === 'Statistical Anomalies') {
                return (<ToggleCard key={category} enabled={enableAnomalyDetection} onToggle={setEnableAnomalyDetection} title={category} description="Detect and alert on abnormal tool call counts and error counts per session." badge={threatBadgeIds(RULE_OWASP_THREATS.anomaly)}>
              <AnomalyLimitsFields anomalyToolCallLimit={anomalyToolCallLimit} setAnomalyToolCallLimit={setAnomalyToolCallLimit} anomalyErrorLimit={anomalyErrorLimit} setAnomalyErrorLimit={setAnomalyErrorLimit}/>
            </ToggleCard>);
            }
            return (<ToggleCard key={category} enabled={false} onToggle={() => { }} title={category} description="Coming soon — this anomaly category is not yet available." disabled/>);
        })}
    </SectionLayout>);
}
