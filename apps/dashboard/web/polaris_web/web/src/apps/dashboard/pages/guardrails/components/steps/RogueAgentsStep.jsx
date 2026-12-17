import { Checkbox } from "@shopify/polaris";

export const rogueAgentsDescription = "Evaluate whether an agent’s tool activity serves the user’s stated task. Detections are logged in shadow mode.";

export const RogueAgentsConfig = {
    number: 14,
    title: "Rogue Agents",
    validate: () => ({ isValid: true, errorMessage: null }),
    getSummary: ({ enableRogueAgents }) => enableRogueAgents ? "Enabled in shadow mode" : null,
};

const RogueAgentsStep = ({ enabled, onChange }) => (
    <Checkbox
        label="Enable rogue-agent detection"
        checked={enabled}
        onChange={onChange}
        helpText={rogueAgentsDescription}
    />
);

export default RogueAgentsStep;
