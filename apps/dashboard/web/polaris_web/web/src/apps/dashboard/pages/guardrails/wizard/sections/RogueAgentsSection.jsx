import ToggleCard from '../components/ToggleCard';
import { RogueAgentPromptField, rogueAgentsDescription } from '../../components/steps/RogueAgentsStep';
import SectionLayout from './SectionLayout';

export default function RogueAgentsSection({ enabled, onChange, prompt, onPromptChange }) {
    return (
        <SectionLayout kicker="Agent controls" title="Rogue agents">
            <ToggleCard
                enabled={enabled}
                onToggle={onChange}
                title="Enable rogue-agent detection"
                description={rogueAgentsDescription}
            >
                <RogueAgentPromptField prompt={prompt} onPromptChange={onPromptChange} />
            </ToggleCard>
        </SectionLayout>
    );
}
