import { useState } from "react";
import { Text, Tooltip } from "@shopify/polaris";
import observeApi from "@/apps/dashboard/pages/observe/api";
import RiskScoreTooltipContent from "@/apps/dashboard/pages/observe/RiskScoreTooltipContent";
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

// The AI inventory's risk-score hover for an overview tool ({ key, groupKey, riskScore, baseRiskScore, riskReason }).
// The tooltip is there from the start (it opens only on mouse enter), and its factors fill in once loaded on first hover.
export default function RiskScoreHover({ tool, children }) {
    const [factors, setFactors] = useState(null);
    const load = () => {
        if (factors) return;
        factorsOf(tool).then((loaded) => loaded && setFactors(loaded));
    };
    const score = Number(tool.riskScore);
    // Like wrapRiskScoreTooltip: saved factors first, then the older one-line reason.
    const content = !factors?.length && tool.riskReason && tool.baseRiskScore
        ? <Text>{tool.riskReason}</Text>
        : <RiskScoreTooltipContent riskScore={score} status={observeFunc.getStatus(score)} factors={factors || []} />;
    return (
        <span onMouseEnter={load} onFocus={load}>
            <Tooltip dismissOnMouseOut content={content}>{children}</Tooltip>
        </span>
    );
}
