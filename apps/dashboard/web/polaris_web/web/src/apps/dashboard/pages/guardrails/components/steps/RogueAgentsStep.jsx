import { Checkbox, Select, TextField, VerticalStack } from "@shopify/polaris";
import { appendTemplatePrompt, PREDEFINED_CUSTOM_PROMPTS } from "../predefinedCustomPrompts";

export const rogueAgentsDescription = "Evaluate whether an agent’s tool activity serves the user’s stated task. Detections are logged in shadow mode.";


export const RogueAgentsConfig = {
    number: 14,
    title: "Rogue Agents",
    getSummary: ({ enableRogueAgents }) => enableRogueAgents ? "Enabled in shadow mode" : null,
};

const presetOptions = [
    { label: "Choose a preset", value: "" },
    ...PREDEFINED_CUSTOM_PROMPTS.map(({ id, label }) => ({ label, value: id })),
];

export function RogueAgentPromptField({ prompt, onPromptChange }) {
    return (
        <VerticalStack gap="3">
            <Select
                label="Add an instruction preset"
                options={presetOptions}
                value=""
                onChange={(id) => {
                    const preset = PREDEFINED_CUSTOM_PROMPTS.find((template) => template.id === id);
                    if (preset) onPromptChange(appendTemplatePrompt(prompt, preset));
                }}
            />
            <TextField
                label="Additional detection instructions"
                value={prompt}
                onChange={onPromptChange}
                multiline={6}
                autoComplete="off"
                helpText="Optional. Describe tool actions, limits, or approved workflows specific to your environment. These instructions supplement the built-in detector and use the tool evidence available to it."
            />
        </VerticalStack>
    );
}

const RogueAgentsStep = ({ enabled, onChange, prompt, onPromptChange }) => (
    <VerticalStack gap="3">
        <Checkbox
            label="Enable rogue-agent detection"
            checked={enabled}
            onChange={onChange}
            helpText={rogueAgentsDescription}
        />
        {enabled && <RogueAgentPromptField prompt={prompt} onPromptChange={onPromptChange} />}
    </VerticalStack>
);

export default RogueAgentsStep;
