import ToggleCard from '../components/ToggleCard';
import { rogueAgentsDescription } from '../../components/steps/RogueAgentsStep';
import SectionLayout from './SectionLayout';

export default function RogueAgentsSection({ enabled, onChange }) {
    return (
        <SectionLayout kicker="Agent controls" title="Rogue agents">
            <ToggleCard
                enabled={enabled}
                onToggle={onChange}
                title="Enable rogue-agent detection"
                description={rogueAgentsDescription}
            />
        </SectionLayout>
    );
}
