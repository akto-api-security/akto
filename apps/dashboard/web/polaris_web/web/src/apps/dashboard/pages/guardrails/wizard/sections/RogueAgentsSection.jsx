import ToggleCard from '../components/ToggleCard';
import SectionHeader from '../components/SectionHeader';
import ControlInfoIcon from '../../components/ControlInfoIcon';
import { PREDEFINED_CUSTOM_PROMPTS } from '../../components/predefinedCustomPrompts';
import { PresetInstructionField } from '../../components/steps/RogueAgentsStep';
export default function RogueAgentsSection({ selectedTemplateIds = [], onToggleTemplate, presetPrompts = {}, onChangePresetPrompt, }) {
    return (<div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <SectionHeader kicker="Agent controls" title="Rogue agents" description="Stop agents from acting outside their remit. Selected rules are evaluated as LLM prompt based detection."/>

      {PREDEFINED_CUSTOM_PROMPTS.map((template) => {
            const enabled = selectedTemplateIds.includes(template.id);
            return (<ToggleCard key={template.id} enabled={enabled} onToggle={() => onToggleTemplate?.(template.id)} title={template.label} description={template.description} titleAddon={<ControlInfoIcon description={template.info} examples={[]}/>}>
            <PresetInstructionField template={template} value={presetPrompts[template.id]} onChange={(value) => onChangePresetPrompt?.(template.id, value)}/>
          </ToggleCard>);
        })}
    </div>);
}
