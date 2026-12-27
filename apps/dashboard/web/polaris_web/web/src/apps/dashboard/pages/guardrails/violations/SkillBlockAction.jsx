import { useMemo } from "react";
import { Box, Button } from "@shopify/polaris";
import PersistStore from "@/apps/main/PersistStore";
import { isEndpointSecurityCategory } from "@/apps/main/labelHelper";
import { usePermissions } from "@/util/permissions";
import func from "@/util/func";
import AllowedAction from "@/apps/dashboard/components/shared/AllowedAction";
import collectionApi from "../../observe/api_collections/api";
import { resolveSkillCollectionId } from "../../observe/api_collections/endpointShieldHelper";
import { extractSkillName } from "../../threat_detection/constants/guardrailRuleDefinitions";
import { parseAktoPayload } from "./violationsData";

export function skillBlockTarget({ filterId, url, host, payload, rule }) {
    if (!isEndpointSecurityCategory()) return null;
    const pathName = String(url || "").match(/^(?:https?:\/\/[^/]+)?\/skills\/([^/?#]+)/i)?.[1];
    if (!pathName && filterId !== "skill_evaluation" && !/^malicious_skill_detected(?:~|$)/i.test(filterId)) return null;

    const { req } = parseAktoPayload(payload);
    const skillName = req?.skill_name || pathName || extractSkillName(rule) || extractSkillName(filterId);
    // Agent collections use <device>.ai-agent.<agent>, plugins use <device>.<agent>.<plugin>.
    const parts = host?.split(".") || [];
    const agentFromHost = parts[1] === "ai-agent" ? parts[2] : parts[1];
    const agent = req?.agent || (parts.length >= 3 ? agentFromHost : null);
    return { host, skillName, agent };
}

export default function SkillBlockAction({ target }) {
    const { host, skillName, agent } = target;
    const { canCall } = usePermissions();
    const hostNameMap = PersistStore(state => state.hostNameMap);
    const collectionsMap = PersistStore(state => state.collectionsMap);
    const collectionId = useMemo(() => resolveSkillCollectionId(host, hostNameMap, collectionsMap),
        [host, hostNameMap, collectionsMap]);

    const block = async () => {
        try {
            await collectionApi.updateSkillBlockStatus([Number(collectionId)], skillName, true, [agent]);
            func.setToast(true, false, "Skill blocked successfully");
        } catch (error) {
            func.setToast(true, true, error?.response?.data?.actionErrors?.[0] || error?.message || "Could not block skill");
        }
    };

    return (
        <Box padding="4">
            <AllowedAction allowed={canCall("api/updateSkillBlockStatus")}>
                <Button destructive disabled={!collectionId || !skillName || !agent} onClick={block}>
                    Block skill
                </Button>
            </AllowedAction>
        </Box>
    );
}
