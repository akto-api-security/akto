import { ALL_VALUES_SENTINEL } from '../../../components/shared/DropdownSearch';
import { isEndpointSecurityCategory } from '../../../../main/labelHelper';
import {
  groupCollectionsByAgent,
  groupCollectionsByLLM,
  groupCollectionsByService,
} from '../../observe/agentic/constants';
import { ENTERPRISE_LICENSE_COMPLIANCE_ORIGIN } from '../components/enterpriseLicenseComplianceCatalog';
import { allOwaspTiles, coveredOwaspIdsFromPolicy } from '../wizard/coverage';
import { isVisibilityOnly, resolveClientKey, splitPolicyServers } from '../serverTargetingUtils';
import { GUARDRAIL_BEHAVIOUR, normalizeBehaviourValue, SEVERITY } from '../utils';

export const isSystemPolicy = (rowOrPolicy) => {
  const createdBy = rowOrPolicy?.createdBy || rowOrPolicy?.originalData?.createdBy || '';
  return createdBy.toLowerCase().includes('system');
};

export const determineCategoryFromPolicy = (policy) => {
  if (policy?.piiTypes?.length > 0) return 'Data Privacy';
  if (policy?.deniedTopics?.length > 0) return 'Topic Filtering';
  return 'Content Safety';
};

export const getEffectiveSelectedMcpServers = (policy) => {
  if (policy?.selectedMcpServersV2?.length > 0) return policy.selectedMcpServersV2;
  if (policy?.selectedMcpServers?.length > 0) {
    return policy.selectedMcpServers.map((serverId) => ({
      id: serverId,
      name: serverId,
    }));
  }
  return [];
};

export const getEffectiveServers = (policy, allCollections = []) => {
  const { agents, llms } = splitPolicyServers(policy, allCollections);
  const dedupedAgents = isEndpointSecurityCategory()
    ? [...new Set(agents.map((a) => resolveClientKey(a.name || a.id)))]
    : agents;
  return {
    mcp: getEffectiveSelectedMcpServers(policy),
    agents: dedupedAgents,
    llms,
  };
};

export const isWildcardOnly = (arr) =>
  arr.length === 1 && (arr[0] === ALL_VALUES_SENTINEL || arr[0]?.name === ALL_VALUES_SENTINEL);

export const scopePart = (negated, arr, singular, plural) => {
  const count = arr.length;
  if (negated) return count > 0 ? `All ${plural} except ${count}` : `All ${plural}`;
  if (isWildcardOnly(arr)) return `All ${plural}`;
  return count > 0 ? `${count} ${count > 1 ? plural : singular}` : null;
};

export const getEffectiveRegexPatterns = (policy) => {
  if (policy?.regexPatternsV2?.length > 0) return policy.regexPatternsV2;
  if (policy?.regexPatterns?.length > 0) {
    return policy.regexPatterns.map((pattern) => ({
      pattern,
      behavior: 'block',
    }));
  }
  return [];
};

export const sortPinnedSystemPolicies = (systemRows) =>
  [...systemRows].sort((a, b) => {
    if (a.status !== b.status) return a.status === 'Active' ? -1 : 1;
    const tsA = a.originalData?.updatedTimestamp ?? a.originalData?.createdTimestamp ?? 0;
    const tsB = b.originalData?.updatedTimestamp ?? b.originalData?.createdTimestamp ?? 0;
    return tsB - tsA;
  });

export const getAssetCoverageLabel = (policy, allCollections = []) => {
  if (policy.applyToAllServers || policy.applyToAllServers == null) {
    return 'All assets';
  }
  const { mcp, agents, llms } = getEffectiveServers(policy, allCollections);
  const parts = [
    scopePart(policy.negatedMcpServers, mcp, 'MCP server', 'MCP servers'),
    scopePart(policy.negatedAgentServers, agents, 'agent', 'agents'),
    scopePart(policy.negatedLlmServers, llms, 'LLM', 'LLMs'),
  ].filter(Boolean);
  return parts.length ? parts.join(', ') : 'No assets';
};

export const getUserCoverageLabel = (policy, { titleCaseDevices = false } = {}) => {
  if (!isEndpointSecurityCategory()) return null;
  const targetTags = policy.targetTags || {};
  const targetDeviceIds = policy.targetDeviceIds || [];
  const negatedTargetTags = policy.negatedTargetTags || {};
  const negatedTargetDeviceIds = !!policy.negatedTargetDeviceIds;
  const tagKeyCount = Object.keys(targetTags).filter(
    (k) => (targetTags[k] || []).length > 0 || negatedTargetTags[k]
  ).length;
  if (tagKeyCount === 0 && targetDeviceIds.length === 0 && !negatedTargetDeviceIds) {
    return 'All users';
  }
  const userParts = Object.entries(targetTags)
    .filter(([key, values]) => (values || []).length > 0 || negatedTargetTags[key])
    .map(([key, values]) => {
      const label = `${key.charAt(0).toUpperCase()}${key.slice(1)}${values.length !== 1 ? 's' : ''}`;
      return negatedTargetTags[key]
        ? values.length > 0
          ? `All ${label} except ${values.length}`
          : `All ${label}`
        : `${values.length} ${label}`;
    });
  if (targetDeviceIds.length > 0 || negatedTargetDeviceIds) {
    const base = titleCaseDevices ? 'User' : 'user';
    const label = `${base}${targetDeviceIds.length !== 1 ? 's' : ''}`;
    userParts.push(
      negatedTargetDeviceIds
        ? targetDeviceIds.length > 0
          ? `All ${label} except ${targetDeviceIds.length}`
          : `All ${label}`
        : `${targetDeviceIds.length} ${label}`
    );
  }
  return userParts.join(', ') || 'Selected users';
};

export const getPolicyDetailLine = (policy) => {
  const parts = [];
  if (policy.contentFiltering?.promptAttacks) parts.push('Prompt attacks');
  if (policy.contentFiltering?.harmfulCategories) parts.push('Harmful categories');
  if (policy.contentFiltering?.code) parts.push('Code detection');
  const userDeniedTopics = (policy.deniedTopics || []).filter(
    (t) => t?.origin !== ENTERPRISE_LICENSE_COMPLIANCE_ORIGIN
  );
  if (userDeniedTopics.length > 0) {
    parts.push(
      `${userDeniedTopics.length} denied topic${userDeniedTopics.length === 1 ? '' : 's'}`
    );
  }
  if (policy.piiTypes?.length > 0) {
    parts.push(`${policy.piiTypes.length} PII type${policy.piiTypes.length === 1 ? '' : 's'}`);
  }
  if (policy.anomalyDetection?.enabled) parts.push('Anomaly detection');
  if (policy.rogueAgentDetectionEnabled) parts.push('Rogue-agent detection (shadow)');
  if (policy.tokenLimitDetection?.enabled) parts.push('Token limit');
  if (policy.llmRule?.enabled || policy.llmRule?.userPrompt) parts.push('Custom LLM rule');
  return parts.slice(0, 3).join(' · ');
};

export const getBehaviourLabel = (policy) => {
  const behaviour = normalizeBehaviourValue(policy?.behaviour);
  const labels = {
    [GUARDRAIL_BEHAVIOUR.BLOCK]: 'Block',
    [GUARDRAIL_BEHAVIOUR.WARN]: 'Warn',
    [GUARDRAIL_BEHAVIOUR.ALERT]: 'Alert',
    [GUARDRAIL_BEHAVIOUR.APPROVAL]: 'Approval',
    [GUARDRAIL_BEHAVIOUR.HUMAN_APPROVAL]: 'Approval',
  };
  return labels[behaviour] || 'Block';
};

export const getBehaviourTone = (policy) => {
  const behaviour = normalizeBehaviourValue(policy?.behaviour);
  if (behaviour === GUARDRAIL_BEHAVIOUR.ALERT || behaviour === GUARDRAIL_BEHAVIOUR.WARN) {
    return 'alert';
  }
  if (
    behaviour === GUARDRAIL_BEHAVIOUR.APPROVAL ||
    behaviour === GUARDRAIL_BEHAVIOUR.HUMAN_APPROVAL
  ) {
    return 'approval';
  }
  return 'block';
};

/**
 * covered = active policy covers the risk for all assets
 * partial = active policy covers it for selected assets only
 * gap = no active policy covers it
 */
export function computeOwaspCoverage(policies = []) {
  const tiles = allOwaspTiles();
  const statusById = {};
  tiles.forEach((t) => {
    statusById[t.id] = 'gap';
  });

  (policies || [])
    .filter((p) => p?.active)
    .forEach((policy) => {
      const ids = coveredOwaspIdsFromPolicy(policy);
      const allAssets = policy.applyToAllServers || policy.applyToAllServers == null;
      ids.forEach((id) => {
        if (!statusById[id]) return;
        if (allAssets) {
          statusById[id] = 'covered';
        } else if (statusById[id] !== 'covered') {
          statusById[id] = 'partial';
        }
      });
    });

  const resultTiles = tiles.map((t) => ({
    id: t.id,
    name: t.name,
    status: statusById[t.id] || 'gap',
  }));
  const covered = resultTiles.filter((t) => t.status === 'covered').length;
  const partial = resultTiles.filter((t) => t.status === 'partial').length;
  const gap = resultTiles.filter((t) => t.status === 'gap').length;
  const score = Math.round(((covered + 0.5 * partial) / (resultTiles.length || 1)) * 100);

  let headline = 'No active protection';
  if (covered === resultTiles.length) headline = 'Full protection';
  else if (covered > 0 || partial > 0) headline = 'Partial protection';

  return {
    tiles: resultTiles,
    covered,
    partial,
    gap,
    score,
    headline,
  };
}

export function countInventory(allCollections = []) {
  const nonVisibility = (allCollections || []).filter((c) => !isVisibilityOnly(c));
  if (isEndpointSecurityCategory()) {
    const serviceGroups = groupCollectionsByService(nonVisibility);
    const agentGroups = groupCollectionsByAgent(nonVisibility);
    const llmGroups = groupCollectionsByLLM(nonVisibility);
    return {
      agents: agentGroups.length,
      mcp: serviceGroups.filter((g) => g.clientType === 'MCP Server').length,
      llm: llmGroups.length,
    };
  }
  const mcp = nonVisibility.filter((c) =>
    c.envType?.some((t) => t.keyName === 'mcp-server')
  ).length;
  const agents = nonVisibility.filter((c) =>
    c.envType?.some((t) => t.keyName === 'gen-ai')
  ).length;
  const llm = nonVisibility.filter((c) =>
    c.envType?.some((t) => t.keyName === 'browser-llm')
  ).length;
  return { agents, mcp, llm };
}

/**
 * Agents (canonical keys) not targeted by any active policy.
 * Returns 0 when any active policy applies to all servers.
 */
export function countUnprotectedAgents(policies = [], allCollections = []) {
  const active = (policies || []).filter((p) => p?.active);
  if (active.some((p) => p.applyToAllServers || p.applyToAllServers == null)) {
    return { count: 0, label: 'agents' };
  }

  const nonVisibility = (allCollections || []).filter((c) => !isVisibilityOnly(c));
  let allAgentKeys = [];
  if (isEndpointSecurityCategory()) {
    allAgentKeys = groupCollectionsByAgent(nonVisibility).map((g) => g.groupKey);
  } else {
    allAgentKeys = [
      ...new Set(
        nonVisibility
          .filter((c) => c.envType?.some((t) => t.keyName === 'gen-ai'))
          .map((c) => c.hostName || c.displayName || c.name)
          .filter(Boolean)
      ),
    ];
  }
  if (allAgentKeys.length === 0) return { count: 0, label: 'agents' };

  const covered = new Set();
  active.forEach((policy) => {
    const { agents } = getEffectiveServers(policy, allCollections);
    if (policy.negatedAgentServers) {
      // Exclude mode with zero selected means all agents.
      if (agents.length === 0 || isWildcardOnly(agents)) {
        allAgentKeys.forEach((k) => covered.add(k));
        return;
      }
      const excluded = new Set(
        agents.map((a) => (typeof a === 'string' ? a : resolveClientKey(a.name || a.id)))
      );
      allAgentKeys.forEach((k) => {
        if (!excluded.has(k)) covered.add(k);
      });
      return;
    }
    if (isWildcardOnly(agents)) {
      allAgentKeys.forEach((k) => covered.add(k));
      return;
    }
    agents.forEach((a) => {
      const key = typeof a === 'string' ? a : resolveClientKey(a.name || a.id);
      if (key) covered.add(key);
    });
  });

  const unprotected = allAgentKeys.filter((k) => !covered.has(k)).length;
  return { count: unprotected, label: unprotected === 1 ? 'agent' : 'agents' };
}

export function policyNeedsAttention(policy, triggers7d = 0) {
  if (policy?.isDraft) return true;
  if (!policy?.active) return true;
  const behaviour = normalizeBehaviourValue(policy.behaviour);
  if (behaviour === GUARDRAIL_BEHAVIOUR.ALERT && Number(triggers7d) > 0) return true;
  return false;
}

/** ASI ids an inactive policy or draft would cover if published/enabled (for inline hints). */
export function gapIdsClosedByPolicy(policy, coverage) {
  if (!policy || (policy.active && !policy.isDraft)) return [];
  const wouldCover = coveredOwaspIdsFromPolicy(policy);
  return (coverage?.tiles || [])
    .filter((t) => t.status === 'gap' && wouldCover.has(t.id))
    .map((t) => t.id);
}

export function buildPolicySubtitle(policyCount, inventory, accountLabel) {
  const bits = [];
  if (inventory?.mcp > 0) bits.push(`${inventory.mcp} MCP server${inventory.mcp === 1 ? '' : 's'}`);
  if (inventory?.agents > 0) bits.push(`${inventory.agents} agent${inventory.agents === 1 ? '' : 's'}`);
  // users count is unknown without a dedicated API — omit rather than invent
  const base = `${policyCount} polic${policyCount === 1 ? 'y' : 'ies'}`;
  if (bits.length === 0) {
    return accountLabel ? `${base} across ${accountLabel}.` : `${base}.`;
  }
  const guarding = `guarding ${bits.join(', ')}`;
  return accountLabel ? `${base} ${guarding} across ${accountLabel}.` : `${base} ${guarding}.`;
}

export function defaultSeverity(policy) {
  return (policy?.severity || SEVERITY.MEDIUM.value).toUpperCase();
}
