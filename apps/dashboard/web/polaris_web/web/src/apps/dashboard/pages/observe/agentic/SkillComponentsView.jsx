import React, { useState, useEffect } from "react";
import { Box, Spinner, VerticalStack, Text, HorizontalStack, Badge } from "@shopify/polaris";
import SkillMarkdownViewer from "./SkillEvidenceView";
import observeApi from "../api";
import PersistStore from "../../../../main/PersistStore";

// The skill's markdown plus the evidence cyborg ingested with it: skill_annotations (offsets into
// skill_content) and skill_verdict. contentOffset is where skill_content starts in the markdown,
// after the "# name / description" header, so the annotations' offsets can be shifted onto it.
// Returns null when the sample is not this skill's.
export function parseSkillSample(sampleMessage, skillName) {
    try {
        const parsed = typeof sampleMessage === "string" ? JSON.parse(sampleMessage) : sampleMessage;
        const bodyStr = parsed?.request?.body || parsed?.requestPayload || "{}";
        const body = JSON.parse(bodyStr);
        if (!body.skill_name) return null;
        // Only return content for the specific skill being viewed
        if (skillName && body.skill_name.toLowerCase() !== skillName.toLowerCase()) return null;
        const header = `# ${body.skill_name}\n\n` +
            (body.skill_description ? `**${body.skill_description}**\n\n` : "");
        return {
            markdown: header + (body.skill_content || ""),
            evidence: {
                annotations: Array.isArray(body.skill_annotations) ? body.skill_annotations : [],
                verdict: body.skill_verdict || null,
                contentOffset: header.length,
            },
        };
    } catch (_) {
        return null;
    }
}

// Skill invocation traffic can land on any of the skill's declaring collections, and the sample
// storage key's URL format (full hostname vs. path-only) varies by environment — the server resolves
// both in one query (AgenticObserveAction.fetchComponentContent), trying hintCollectionId (the
// collection the skill row was attributed to) first. Shared by SkillComponentsView (asset opened
// directly) and SkillDetailPanel (skill drilled into from an Agent/MCP components list).
//
// Returns { markdown, collectionId, evidence } (collectionId is the one content was actually found in — a
// plugin-bundled skill lives directly in the plugin's own collection, so callers can look up that
// collection's plugin-name tag from it to show "bundled by plugin X"; evidence is parseSkillSample's).
// Rejects if the lookup fails, so callers can tell "no content" from "couldn't load".
export async function fetchSkillMarkdownFromCollections(collectionIds, skillName, hintCollectionId) {
    const resp = await observeApi.fetchComponentContent({
        kind: "skill", name: skillName, apiCollectionIds: collectionIds || [], hintCollectionId,
    });
    if (!resp?.found) return { markdown: null, collectionId: null, evidence: null };
    return { markdown: resp.markdown, collectionId: resp.apiCollectionId, evidence: resp.evidence || null };
}

// Plugin-name tag off the collection a skill's content was actually found in (see
// fetchSkillMarkdownFromCollections above) — same collection-tag lookup ApiDetails.jsx uses.
export function getOwningPluginNameForCollection(collectionId) {
    if (!collectionId) return null;
    const allCollections = PersistStore.getState().allCollections;
    const collection = allCollections?.find(c => c.id === collectionId);
    const tag = collection?.envType?.find(t => t.keyName === "plugin-name");
    return tag?.value || null;
}

export default function SkillComponentsView({ asset, hideOwningPlugin, fetchMarkdown = fetchSkillMarkdownFromCollections, entityLabel = "skill" }) {
    const [markdown, setMarkdown] = useState(null);
    const [evidence, setEvidence] = useState(null);
    const [owningPluginName, setOwningPluginName] = useState(null);
    const [loading, setLoading] = useState(true);
    const [error, setError] = useState(false);

    useEffect(() => {
        const collectionIds = asset?.collectionIds;
        if (!collectionIds?.length) { setLoading(false); return; }
        let cancelled = false;
        setError(false);

        (async () => {
            try {
                const { markdown: found, collectionId, evidence: foundEvidence } = await fetchMarkdown(collectionIds, asset.name);
                if (!cancelled) {
                    setMarkdown(found || "");
                    setEvidence(foundEvidence || null);
                    setOwningPluginName(getOwningPluginNameForCollection(collectionId));
                }
            } catch {
                if (!cancelled) { setMarkdown(""); setEvidence(null); setOwningPluginName(null); setError(true); }
            } finally {
                if (!cancelled) setLoading(false);
            }
        })();
        return () => { cancelled = true; };
    }, [asset?.id, asset?.collectionIds, asset?.name, fetchMarkdown]);

    if (loading) {
        return <Box padding="4"><Spinner accessibilityLabel="Loading" size="small" /></Box>;
    }

    if (error) {
        return (
            <Box padding="8">
                <VerticalStack gap="1" inlineAlign="center">
                    <Text variant="bodySm" fontWeight="semibold">Couldn't load content</Text>
                    <Text variant="bodySm" color="subdued">Something went wrong while loading this content. Try again in a moment.</Text>
                </VerticalStack>
            </Box>
        );
    }

    if (!markdown) {
        return (
            <Box padding="8">
                <VerticalStack gap="1" inlineAlign="center">
                    <Text variant="bodySm" fontWeight="semibold">No content available</Text>
                    <Text variant="bodySm" color="subdued">No content captured. Some sources (e.g. Claude Compliance) report only that a skill was created, without its content.</Text>
                </VerticalStack>
            </Box>
        );
    }

    return (
        <Box className="agentic-flex-fill">
            {!hideOwningPlugin && owningPluginName && (
                <Box paddingInlineStart="5" paddingInlineEnd="5" paddingBlockStart="5">
                    <HorizontalStack gap="1" blockAlign="center">
                        <Badge size="small" status="info">{owningPluginName}</Badge>
                        <Text variant="bodySm" color="subdued">{`uses this ${entityLabel}`}</Text>
                    </HorizontalStack>
                </Box>
            )}
            <Box
                paddingBlockStart="5"
                paddingBlockEnd="5"
                paddingInlineStart="5"
                paddingInlineEnd="5"
            >
                <SkillMarkdownViewer markdown={markdown} evidence={evidence} />
            </Box>
        </Box>
    );
}
