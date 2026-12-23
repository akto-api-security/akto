/** @jest-environment jsdom */
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { AppProvider } from "@shopify/polaris";
import en from "@shopify/polaris/locales/en.json";
import { isEndpointSecurityCategory } from "@/apps/main/labelHelper";
import { usePermissions } from "@/util/permissions";
import request from "@/util/request";
import func from "@/util/func";
import SkillBlockAction, { skillBlockTarget } from "./SkillBlockAction";

jest.mock("@/util/request", () => jest.fn());
jest.mock("@/util/func", () => ({ setToast: jest.fn(), isSampleEnvelope: o => !!o.requestPayload }));
jest.mock("@/util/permissions", () => ({ usePermissions: jest.fn(), NO_PERMISSION_REASON: "No permission" }));
jest.mock("@/apps/main/labelHelper", () => ({ isEndpointSecurityCategory: jest.fn() }));
jest.mock("@/apps/main/PersistStore", () => select => select({
    hostNameMap: { "-557433424": "laptop.ai-agent.claude", 48: "laptop" },
    collectionsMap: { 84: "laptop.cursor.plugin" },
}));
jest.mock("../../threat_detection/utils/formatUtils", () => ({}));
jest.mock("../../threat_detection/utils/evidenceHighlight", () => ({}));
jest.mock("../../threat_detection/constants/guardrailDescriptions", () => ({}));
jest.mock("../components/owaspConfig", () => ({}));

const event = { host: "laptop.ai-agent.claude", url: "/skills/pdf", filterId: "skill_evaluation" };
const renderAction = row => render(<AppProvider i18n={en}><SkillBlockAction target={skillBlockTarget(row)} /></AppProvider>);

beforeEach(() => {
    window.matchMedia = () => ({ matches: false, addListener() {}, removeListener() {} });
    jest.clearAllMocks();
    isEndpointSecurityCategory.mockReturnValue(true);
    usePermissions.mockReturnValue({ canCall: name => name === "api/updateSkillBlockStatus" });
});

test("only endpoint skill activities get the action", () => {
    expect(skillBlockTarget({ url: "/tool/Skill", filterId: "SkillAccessRejected" })).toBeNull();
    expect(skillBlockTarget({ url: "/config/settings" })).toBeNull();
    isEndpointSecurityCategory.mockReturnValue(false);
    expect(skillBlockTarget(event)).toBeNull();
});

test("passes a negative inventory collection ID unchanged in the existing block request", async () => {
    request.mockResolvedValueOnce({ success: true });
    renderAction({ ...event, apiCollectionId: 777 });
    fireEvent.click(screen.getByRole("button", { name: "Block skill" }));
    expect(request).toHaveBeenCalledWith({
        url: "/api/updateSkillBlockStatus", method: "post",
        data: { apiCollectionIds: [-557433424], skillName: "pdf", isSkillBlocked: true, mcpHosts: ["claude"] },
    });
    await waitFor(() => expect(func.setToast).toHaveBeenCalledWith(true, false, "Skill blocked successfully"));
    expect(request).toHaveBeenCalledTimes(1);
});

test("uses the selected skill payload and allows retry after failure", async () => {
    request.mockRejectedValueOnce({ response: { data: { actionErrors: ["No matching skill records found"] } } });
    const payload = JSON.stringify({ requestPayload: JSON.stringify({ skill_name: "export", agent: "cursor" }) });
    renderAction({ host: "laptop.cursor.plugin", filterId: "skill_evaluation", payload });
    const button = screen.getByRole("button", { name: "Block skill" });
    fireEvent.click(button);
    expect(request.mock.calls[0][0].data).toEqual({ apiCollectionIds: [84], skillName: "export", isSkillBlocked: true, mcpHosts: ["cursor"] });
    await waitFor(() => expect(func.setToast).toHaveBeenCalledWith(true, true, "No matching skill records found"));
    expect(button.getAttribute("aria-disabled")).not.toBe("true");
});

test.each([
    ["missing inventory collection", { ...event, host: "other.ai-agent.claude" }],
    ["unknown agent", { ...event, host: "laptop" }],
    ["unknown skill", { ...event, url: "" }],
    ["missing permission", event],
])("prevents a request for %s", (reason, row) => {
    if (reason === "missing permission") usePermissions.mockReturnValue({ canCall: () => false });
    renderAction(row);
    const button = screen.getByRole("button", { name: "Block skill" });
    expect(button.getAttribute("aria-disabled")).toBe("true");
    fireEvent.click(button);
    expect(request).not.toHaveBeenCalled();
});
