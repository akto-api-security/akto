import { GUARDRAIL_BEHAVIOUR, GUARDRAIL_BEHAVIOUR_OPTIONS } from "../utils";
import { isEndpointSecurityCategory, isAgenticSecurityCategory } from "@/apps/main/labelHelper";
import Store from "../../../store";

const WARN_ENABLED_ACCOUNT_IDS = ['1726615470', '1000000', '1669322524'];

/**
 * Rule behaviours selectable in the current product. "approval" (server pre-approval) is Atlas-only;
 * "human_approval" (per-call pending/poll) is Argus-only. The current value is always kept so a
 * policy saved with an otherwise hidden behaviour still displays it.
 */
export function useBehaviourOptions(currentValue) {
    const isAtlas = isEndpointSecurityCategory();
    const isArgus = isAgenticSecurityCategory();
    const activeAccount = Store(state => state.activeAccount);
    const isWarnEnabled = WARN_ENABLED_ACCOUNT_IDS.includes(String(activeAccount));
    return GUARDRAIL_BEHAVIOUR_OPTIONS.filter((o) => {
        if (o.value === currentValue) return true;
        if (o.value === GUARDRAIL_BEHAVIOUR.APPROVAL) return isAtlas;
        if (o.value === GUARDRAIL_BEHAVIOUR.HUMAN_APPROVAL) return isArgus;
        if (o.value === GUARDRAIL_BEHAVIOUR.WARN) return isAtlas && isWarnEnabled;
        return true;
    });
}
