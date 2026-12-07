import { RULE_OWASP_THREATS, STEP_CONFIG } from '../components/owaspConfig';

/** Unique OWASP tiles from the static catalogue, ordered by id. */
export function allOwaspTiles() {
  const byId = new Map();
  Object.values(RULE_OWASP_THREATS).forEach((threats) => {
    (threats || []).forEach((t) => {
      if (t?.id && !byId.has(t.id)) byId.set(t.id, t);
    });
  });
  STEP_CONFIG.forEach((step) => {
    (step.owaspThreats || []).forEach((t) => {
      if (t?.id && !byId.has(t.id)) byId.set(t.id, t);
    });
  });
  return Array.from(byId.values()).sort((a, b) => a.id.localeCompare(b.id));
}

/**
 * Which OWASP threat ids a policy (saved or draft) covers, based on enabled protections.
 * Draft shape uses the form flags; saved policies use contentFiltering / detection objects.
 */
export function coveredOwaspIdsFromPolicy(policy) {
  if (!policy) return new Set();
  const ids = new Set();

  const promptOn = !!(
    policy.enablePromptAttacks
    || policy.contentFiltering?.promptAttacks
    || policy.contentFilters?.promptAttacks
  );
  const contextOn = !!(
    policy.enableContextPoisoning
    || policy.contentFiltering?.contextPoisoning
    || policy.contentFilters?.contextPoisoning
  );
  const topicsOn = !!(
    policy.enableDeniedTopics
    || (policy.deniedTopics || []).length > 0
  );
  const harmfulOn = !!(
    policy.enableHarmfulCategories
    || policy.contentFiltering?.harmfulCategories
    || policy.contentFilters?.harmfulCategories
  );
  const piiOn = !!(
    policy.enablePiiTypes
    || (policy.piiTypes || []).length > 0
    || (policy.piiFilters || []).length > 0
    || policy.enableSecrets
    || policy.secretsDetection?.enabled
    || policy.enableAnonymize
    || policy.anonymizeDetection?.enabled
    || (policy.regexPatterns || []).length > 0
    || (policy.regexPatternsV2 || []).length > 0
  );
  const codeOn = !!(
    policy.enableCodeFilter
    || policy.contentFiltering?.code
    || policy.contentFilters?.code
    || policy.enableBanCode
    || policy.banCodeDetection?.enabled
  );
  const toolsOn = !!(
    policy.enableToolMisuse
    || policy.enableMaliciousTools
    || policy.enableToolNameDescriptionMismatch
  );
  const anomalyOn = !!(
    policy.enableAnomalyDetection
    || policy.anomalyDetection?.enabled
  );
  const usageOn = !!(
    policy.enableTokenLimit
    || policy.tokenLimitDetection?.enabled
  );
  const serverScoped = !!(
    policy.applyToAllServers
    || (policy.selectedMcpServers || []).length
    || (policy.selectedAgentServers || []).length
    || (policy.selectedBrowserLlms || []).length
    || (policy.selectedMcpServersV2 || []).length
    || (policy.selectedAgentServersV2 || []).length
    || (policy.selectedLlmServersV2 || []).length
  );

  const add = (ruleKey) => {
    (RULE_OWASP_THREATS[ruleKey] || []).forEach((t) => ids.add(t.id));
  };

  if (promptOn) add('promptInjection');
  if (contextOn) add('contextPoisoning');
  if (topicsOn || harmfulOn) {
    // Denied topics and harmful categories map to ASI09 in RULE_OWASP_THREATS via intentVerification / step config
    ids.add('ASI09');
  }
  if (piiOn) {
    add('pii');
    add('regex');
    add('secrets');
    add('anonymize');
  }
  if (codeOn) {
    add('codeFilter');
    add('banCode');
  }
  if (toolsOn) {
    add('toolMisuse');
    add('maliciousTools');
    add('toolNameDescriptionMismatch');
  }
  if (anomalyOn) add('anomaly');
  if (usageOn) ids.add('ASI08');
  // Scope alone is not protection — only count server threats when something is actually on.
  const anyProtection = promptOn || contextOn || topicsOn || harmfulOn || piiOn || codeOn
    || toolsOn || anomalyOn || usageOn;
  if (serverScoped && anyProtection) add('server');

  return ids;
}

/** Checklist lines for the Policy strength card, from draft form flags. */
export function buildDraftChecklist(draft = {}) {
  const lines = [];
  if (draft.enablePromptAttacks) {
    const level = String(draft.promptAttackLevel || 'high').toLowerCase();
    lines.push(`Prompt injection filter · ${level}`);
  }
  if (draft.enableContextPoisoning) {
    lines.push('Context poisoning detection');
  }
  if (draft.enableDeniedTopics) {
    const n = (draft.selectedDefaultBlockKeys?.size || 0) + (draft.deniedTopics?.length || 0);
    lines.push(n > 0 ? `Denied topics · ${n}` : 'Denied topics');
  }
  if (draft.enableHarmfulCategories) {
    const settings = draft.harmfulCategoriesSettings || {};
    const n = Object.values(settings).filter((v) => v && String(v).toLowerCase() !== 'none').length;
    lines.push(n > 0 ? `Harmful content · ${n} categories` : 'Harmful content');
  }
  if (draft.enablePiiTypes || draft.enableSecrets || draft.enableAnonymize
      || (draft.regexPatterns || []).length > 0) {
    const n = (draft.piiTypes || []).length;
    lines.push(n > 0 ? `PII redaction · ${n} types` : 'Sensitive information filters');
  }
  if (draft.enableCodeFilter || draft.enableBanCode) {
    lines.push('Advanced code detection');
  }
  if (draft.enableToolMisuse || draft.enableMaliciousTools || draft.enableToolNameDescriptionMismatch) {
    lines.push('Tools guardrails');
  }
  if (draft.enableAnomalyDetection) {
    lines.push('Anomaly detection');
  }
  if (draft.enableTokenLimit) {
    lines.push('Usage-based token limit');
  }
  if (draft.enableGibberishDetection || draft.enableSentiment) {
    lines.push('Language safety');
  }
  if (draft.enableLlmPrompt || draft.enableExternalModel) {
    lines.push('Custom guardrails');
  }
  return lines;
}

const TIP_FOR_ASI = {
  ASI01: { section: 'Content & policy', label: 'ASI01 Agent Goal Hijack' },
  ASI02: { section: 'Tools guardrails', label: 'ASI02 Tool Misuse' },
  ASI03: { section: 'Sensitive information', label: 'ASI03 Identity Abuse' },
  ASI04: { section: 'Tools guardrails', label: 'ASI04 Agentic Supply Chain' },
  ASI05: { section: 'Advanced code detection', label: 'ASI05 Unexpected Code Execution' },
  ASI06: { section: 'Content & policy', label: 'ASI06 Context Poisoning' },
  ASI07: { section: 'Scope', label: 'ASI07 Inter-Agent Comms' },
  ASI08: { section: 'Anomaly detection', label: 'ASI08 Cascading Failures' },
  ASI09: { section: 'Content & policy', label: 'ASI09 Trust Exploitation' },
  ASI10: { section: 'Anomaly detection', label: 'ASI10 Rogue Agents' },
};

/** First uncovered OWASP tile tip, or null when fully covered / empty. */
export function nextGapTip(draft = {}) {
  const covered = coveredOwaspIdsFromPolicy(draft);
  const gap = allOwaspTiles().find((t) => !covered.has(t.id));
  if (!gap) return null;
  const tip = TIP_FOR_ASI[gap.id];
  if (!tip) return { section: gap.name, label: `${gap.id} ${gap.name}` };
  return tip;
}

export function strengthFromDraft(draft = {}) {
  const tiles = allOwaspTiles();
  const covered = coveredOwaspIdsFromPolicy(draft);
  const total = tiles.length || 1;
  const score = Math.round((covered.size / total) * 100);
  let label = 'Weak';
  if (score >= 70) label = 'Strong';
  else if (score >= 40) label = 'Good';
  return {
    score,
    label,
    lit: covered.size,
    total,
    checklist: buildDraftChecklist(draft),
    tip: nextGapTip(draft),
  };
}

export function computeCoverage({ existingPolicies = [], draft = {}, excludeHexId } = {}) {
  const tiles = allOwaspTiles();
  const before = new Set();
  (existingPolicies || []).forEach((p) => {
    if (excludeHexId && p?.hexId === excludeHexId) return;
    coveredOwaspIdsFromPolicy(p).forEach((id) => before.add(id));
  });
  const draftIds = coveredOwaspIdsFromPolicy(draft);
  const after = new Set([...before, ...draftIds]);
  const newlyCovered = [...draftIds].filter((id) => !before.has(id));
  const total = tiles.length || 1;
  const beforePct = Math.round((before.size / total) * 100);
  const afterPct = Math.round((after.size / total) * 100);

  return {
    tiles: tiles.map((t) => ({
      id: t.id,
      name: t.name,
      before: before.has(t.id),
      after: after.has(t.id),
      newly: newlyCovered.includes(t.id),
    })),
    beforePct,
    afterPct,
    delta: afterPct - beforePct,
    newlyCovered,
  };
}

function topicNamesFromPolicy(policy) {
  return (policy?.deniedTopics || [])
    .map((t) => (t?.topic || '').trim().toLowerCase())
    .filter(Boolean);
}

function serverIdsFromPolicy(policy) {
  const ids = new Set();
  (policy?.selectedMcpServers || []).forEach((id) => ids.add(String(id)));
  (policy?.selectedAgentServers || []).forEach((id) => ids.add(String(id)));
  (policy?.selectedBrowserLlms || []).forEach((id) => ids.add(String(id)));
  ;(policy?.selectedMcpServersV2 || []).forEach((s) => {
    if (s?.id != null) ids.add(String(s.id));
  });
  ;(policy?.selectedAgentServersV2 || []).forEach((s) => {
    if (s?.id != null) ids.add(String(s.id));
  });
  ;(policy?.selectedLlmServersV2 || []).forEach((s) => {
    if (s?.id != null) ids.add(String(s.id));
  });
  return ids;
}

/**
 * Pre-flight checks we can derive from existing policies + the draft.
 * Returns only checks we can actually compute.
 */
export function computePreflight({ existingPolicies = [], draft = {}, excludeHexId } = {}) {
  const checks = [];
  const others = (existingPolicies || []).filter((p) => !(excludeHexId && p?.hexId === excludeHexId));

  const draftTopics = new Set(topicNamesFromPolicy(draft));
  if (draftTopics.size > 0) {
    const overlaps = [];
    others.forEach((p) => {
      const shared = topicNamesFromPolicy(p).filter((t) => draftTopics.has(t));
      if (shared.length) {
        overlaps.push({
          policyName: p.name,
          active: !!p.active,
          topics: shared,
        });
      }
    });
    if (overlaps.length) {
      const first = overlaps[0];
      checks.push({
        id: 'topic-overlap',
        status: 'warn',
        title: `Overlaps ${first.policyName}`,
        detail: `${first.active ? 'That policy is active' : 'That policy is inactive'}. Shared denied topic${first.topics.length === 1 ? '' : 's'}: ${first.topics.slice(0, 3).join(', ')}${first.topics.length > 3 ? '…' : ''}.`,
      });
    } else {
      checks.push({
        id: 'topic-overlap',
        status: 'ok',
        title: 'No denied-topic overlaps',
        detail: 'None of your other policies use the same denied topics.',
      });
    }
  }

  const draftAllServers = draft.applyToAllServers !== false;
  const draftServers = serverIdsFromPolicy(draft);
  if (!draftAllServers && draftServers.size > 0) {
    const overlaps = [];
    others.forEach((p) => {
      if (p.applyToAllServers) {
        overlaps.push({ policyName: p.name, active: !!p.active, kind: 'all' });
        return;
      }
      const theirs = serverIdsFromPolicy(p);
      const shared = [...draftServers].filter((id) => theirs.has(id));
      if (shared.length) {
        overlaps.push({ policyName: p.name, active: !!p.active, kind: 'partial', count: shared.length });
      }
    });
    if (overlaps.length) {
      const first = overlaps[0];
      checks.push({
        id: 'server-overlap',
        status: 'warn',
        title: `Overlaps ${first.policyName}`,
        detail: first.kind === 'all'
          ? `${first.active ? 'Active' : 'Inactive'} policy already applies to all assets.`
          : `Shares ${first.count} selected asset${first.count === 1 ? '' : 's'} with that policy.`,
      });
    } else {
      checks.push({
        id: 'server-overlap',
        status: 'ok',
        title: 'No selected-asset overlaps',
        detail: 'Selected assets are unique among your policies.',
      });
    }
  }

  const draftCovered = coveredOwaspIdsFromPolicy(draft);
  if (draftCovered.size === 0) {
    checks.push({
      id: 'no-protections',
      status: 'warn',
      title: 'No protections turned on',
      detail: 'Enable at least one protection before creating this policy.',
    });
  } else {
    checks.push({
      id: 'no-protections',
      status: 'ok',
      title: 'Protections configured',
      detail: `This draft covers ${draftCovered.size} OWASP threat${draftCovered.size === 1 ? '' : 's'}.`,
    });
  }

  return checks;
}
