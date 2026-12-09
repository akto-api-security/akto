import { Box, Text } from "@shopify/polaris";

const TONE_BACKGROUND = {
  neutral: "bg-subdued",
  magic: "bg-magic",
  info: "bg-info-subdued",
};

/**
 * Small rectangular label (4px radius, Polaris border-radius "1") used for categories,
 * OWASP ids, Req/Resp and gains — the design's "tag", as opposed to the pill-shaped Polaris Badge.
 * `off` renders the dashed, struck-through "not applied" look.
 */
export default function GuardrailTag({ children, tone = "neutral", fontWeight = "medium", off = false }) {
  return (
    <Box
      as="span"
      background={off ? "bg-surface" : (TONE_BACKGROUND[tone] || TONE_BACKGROUND.neutral)}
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
        color={off ? "subdued" : undefined}
        textDecorationLine={off ? "line-through" : undefined}
      >
        {children}
      </Text>
    </Box>
  );
}
