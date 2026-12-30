import { buildFallbackDetail } from "./violationsData";

jest.mock("@/apps/main/labelHelper", () => ({
    isEndpointSecurityCategory: () => false,
    isAgenticSecurityCategory: () => true,
}));
jest.mock("@/util/func", () => ({ isSampleEnvelope: () => true }));
jest.mock("../../threat_detection/utils/formatUtils", () => ({ storedRemediationMarkdown: () => null }));
jest.mock("../../threat_detection/utils/evidenceHighlight", () => ({ buildEvidenceVulnerabilitySegments: () => [] }));
jest.mock("../../threat_detection/constants/guardrailDescriptions", () => ({}));
jest.mock("../../threat_detection/constants/guardrailRuleDefinitions", () => ({ getGuardrailRuleInfo: () => null }));
jest.mock("../components/owaspConfig", () => ({}));

function detail(response, behaviourRaw) {
    return buildFallbackDetail({
        type: "Prompt",
        behaviourRaw,
        payload: JSON.stringify({ requestPayload: '{"body":"hello"}', responsePayload: JSON.stringify(response) }),
    });
}

const message = "Please reformulate your request.";
const reason = "Potential secret detected by Password Field.";
const policyResponse = (behaviour, explanation) => ({
    error: { message, data: { blocked_by: "policy_validator", behaviour, reason: explanation } },
});

test.each(["alert", "MASK"])("keeps the reason without a refusal for stored %s events", behaviour => {
    const { promptResponse } = detail(policyResponse(behaviour, reason));
    expect(promptResponse.behaviour).toBe(behaviour);
    expect(promptResponse.passive).toBe(true);
    expect(promptResponse.reason).toBe(reason);
    expect(promptResponse.message).toBeUndefined();
});

test("a missing detection reason never promotes the refusal into alert evidence", () => {
    const result = detail(policyResponse(), "Alert");
    expect(result.promptResponse.reason).toBeUndefined();
    expect(JSON.stringify(result)).not.toContain(message);
});

test("blocks still show the configured message and the detection reason", () => {
    expect(detail(policyResponse("block", reason)).promptResponse).toMatchObject({ message, reason, passive: false });
});

test("preserves real upstream messages on alerts", () => {
    expect(detail({ message: "Upstream response" }, "alert").promptResponse.message).toBe("Upstream response");
});

function responseDetail(responsePayload) {
    const payload = JSON.stringify({ requestPayload: '{"body":"hello"}', responsePayload });
    return buildFallbackDetail({ type: "Prompt", payload }).promptResponse;
}

test.each(["alert", "mask", "block", "warn", "approval", "human_approval"])(
    "separates a %s verdict from the actual upstream response", behaviour => {
        const body = "Upstream reply\n\nsecond paragraph";
        const response = responseDetail(body + "\n\n" + JSON.stringify(policyResponse(behaviour, reason)));
        expect(response).toMatchObject({ responseBody: body, behaviour, reason, blockedBy: "policy_validator" });
        expect(response.message).toBe(["alert", "mask"].includes(behaviour) ? undefined : message);
    }
);

test.each(["plain text", '{"error":{"data":{"blocked_by":"other"}}}', '{"error":'])(
    "keeps upstream text with a non-policy suffix %s", suffix => {
        const body = "First paragraph\n\n" + suffix;
        expect(responseDetail(body).responseBody).toBe(body);
    }
);
