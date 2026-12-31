import { Box, Icon, Tooltip } from "@shopify/polaris";
import { InfoMinor } from "@shopify/polaris-icons";

// Tooltip's own `width` prop is only 'default' | 'wide', so a fixed measure comes from constraining
// the content instead.
const TOOLTIP_WIDTH = "200px";

export default function InfoTooltipIcon({ content, filled = false }) {
    if (!content) return null;
    return (
        <Tooltip content={<Box maxWidth={TOOLTIP_WIDTH}>{content}</Box>} dismissOnMouseOut>
            {filled ? (
                <span style={{ display: "flex" }}>
                    <svg width="16" height="16" viewBox="0 0 16 16" aria-hidden="true">
                        <circle cx="8" cy="8" r="8" fill="var(--p-color-icon-subdued, #8c9196)" />
                        <circle cx="8" cy="5" r="1" fill="white" />
                        <path d="M8 8v3" stroke="white" strokeWidth="1.5" strokeLinecap="round" />
                    </svg>
                </span>
            ) : <Icon source={InfoMinor} color="base" />}
        </Tooltip>
    );
}
