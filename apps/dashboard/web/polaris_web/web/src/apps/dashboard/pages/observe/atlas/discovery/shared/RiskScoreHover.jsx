import { useState } from "react";
import observeApi from "@/apps/dashboard/pages/observe/api";
import observeFunc from "@/apps/dashboard/pages/observe/transform";

// One request per tool and score: the AI inventory's saved risk-score factors.
const requests = new Map();

function factorsOf(tool) {
    const cacheKey = `${tool.key}@${tool.riskScore}`;
    if (!requests.has(cacheKey)) {
        const rowType = tool.key.split("|")[0];
        requests.set(cacheKey, observeApi.fetchAgenticAssetDetail({ groupKey: tool.groupKey, rowType })
            // The factors explain the inventory's score, so they are shown only when it is the score here.
            .then((detail) => (detail?.riskScore === tool.riskScore ? detail.riskScoreFactors || [] : []))
            .catch(() => {
                requests.delete(cacheKey);
                return null;
            }));
    }
    return requests.get(cacheKey);
}

// The AI inventory's risk-score hover for an overview tool ({ key, groupKey, riskScore, baseRiskScore, riskReason }); factors load on first hover.
export default function RiskScoreHover({ tool, children }) {
    const [factors, setFactors] = useState(null);
    const load = () => {
        if (factors) return;
        factorsOf(tool).then((loaded) => loaded && setFactors(loaded));
    };
    return (
        <span onMouseEnter={load} onFocus={load}>
            {observeFunc.wrapRiskScoreTooltip(children, tool.riskScore, tool.baseRiskScore, tool.riskReason, factors)}
        </span>
    );
}
