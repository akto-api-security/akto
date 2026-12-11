import { Box, Text } from "@shopify/polaris";

// Polaris background + text token per tone: the "light fill, dark text" pairing from the design.
const TONES = {
  neutral: { background: "bg-subdued", color: "text" },
  info: { background: "bg-info-subdued", color: "text-info" },
  magic: { background: "bg-magic", color: "text-magic" },
  critical: { background: "bg-critical-subdued", color: "text-critical" },
  caution: { background: "bg-caution-subdued", color: "text-caution" },
  success: { background: "bg-success-subdued", color: "text-success" },
};

/**
 * Small rectangular label (4px radius, Polaris border-radius "1") used for categories, OWASP ids,
 * severity, action, Req/Resp and gains — the design's "tag", as opposed to the pill-shaped Polaris
 * Badge. `off` renders the dashed, struck-through "not applied" look.
 */
export default function GuardrailTag({ children, tone = "neutral", fontWeight = "medium", off = false }) {
  const { background, color } = TONES[tone] || TONES.neutral;
  return (
    <Box
      as="span"
      background={off ? "bg-surface" : background}
      color={off ? "text-subdued" : color}
      borderRadius="1"
      {...(off ? { borderWidth: "1", borderColor: "border", borderStyle: "dashed" } : {})}
      paddingInlineStart="2"
      paddingInlineEnd="2"
      paddingBlockStart="05"
      paddingBlockEnd="05"
    >
      <Text
        as="span"
        variant="bodySm"
        fontWeight={fontWeight}
        textDecorationLine={off ? "line-through" : undefined}
      >
        {children}
      </Text>
    </Box>
  );
}
