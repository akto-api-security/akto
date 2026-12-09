import { useEffect, useReducer } from 'react';
import { Banner, Box } from '@shopify/polaris';
import { ALL_VALUES_SENTINEL } from '../../../../components/shared/DropdownSearch';
import AssetIcon from '../../../observe/agentic/AssetIcon';
import { formatDisplayName } from '../../../observe/agentic/mcpClientHelper';
import { isEndpointSecurityCategory } from '../../../../../main/labelHelper';
import { ConditionRows, conditionsReducer, usePruneStaleConditionValues, sortSelectedFirst } from './ConditionRows';

const TYPE_PREFIXES = ['ai-agent.', 'mcp-server.', 'browser-llm.', 'skill.'];

const stripTypePrefix = (label) => {
  for (const p of TYPE_PREFIXES) if (label.startsWith(p)) return label.slice(p.length);
  return label;
};

/**
 * Shared agent / MCP / LLM condition picker used by ServerSettingsStep and the
 * wizard Scope step. Keeps Include/Exclude and custom values behaviour in one place.
 */
export default function AgenticAssetPicker({
  selectedMcpServers,
  setSelectedMcpServers,
  selectedAgentServers,
  setSelectedAgentServers,
  selectedBrowserLlms,
  setSelectedBrowserLlms,
  negatedAgentServers,
  setNegatedAgentServers,
  negatedMcpServers,
  setNegatedMcpServers,
  negatedLlmServers,
  setNegatedLlmServers,
  mcpServers,
  agentServers,
  browserLlmServers,
  policyBehaviour,
  showConditionError = false,
}) {
  const isBlockMode = policyBehaviour === 'block';
  const isAtlas = isEndpointSecurityCategory();

  const [agenticConditions, agenticDispatch] = useReducer(conditionsReducer, null, () => {
    const conds = [];
    if ((selectedAgentServers || []).length > 0 || negatedAgentServers) {
      conds.push({ type: 'AGENT', values: selectedAgentServers, otherValues: [], negated: negatedAgentServers });
    }
    if ((selectedMcpServers || []).length > 0 || negatedMcpServers) {
      conds.push({ type: 'MCP_SERVER', values: selectedMcpServers, otherValues: [], negated: negatedMcpServers });
    }
    if ((selectedBrowserLlms || []).length > 0 || negatedLlmServers) {
      conds.push({ type: 'LLM', values: selectedBrowserLlms, otherValues: [], negated: negatedLlmServers });
    }
    return conds;
  });

  useEffect(() => {
    setSelectedAgentServers(agenticConditions.filter((c) => c.type === 'AGENT').flatMap((c) => c.values).filter(Boolean));
    setSelectedMcpServers(agenticConditions.filter((c) => c.type === 'MCP_SERVER').flatMap((c) => c.values).filter(Boolean));
    setSelectedBrowserLlms(agenticConditions.filter((c) => c.type === 'LLM').flatMap((c) => c.values).filter(Boolean));
  }, [agenticConditions]);

  const enrichOptions = (options, assetType) =>
    options.map((opt) => {
      const svc = stripTypePrefix(opt.label);
      return { ...opt, label: formatDisplayName(svc), media: <AssetIcon type={assetType} assetTagValue={svc} size={16} /> };
    }).sort((a, b) => a.label.localeCompare(b.label));

  const withMissingSelected = (options, selected) => {
    const known = new Set(options.map((o) => o.value));
    const missing = [];
    const seenMissing = new Set();
    for (const v of selected || []) {
      if (v === ALL_VALUES_SENTINEL || known.has(v) || seenMissing.has(v)) continue;
      seenMissing.add(v);
      missing.push({ value: v, label: v });
    }
    return missing.length ? [...options, ...missing] : options;
  };

  const unionSelected = (...lists) => [...new Set(lists.flat().filter(Boolean))];
  const conditionValuesFor = (type) =>
    agenticConditions.filter((c) => c.type === type).flatMap((c) => c.values || []);

  const mcpSelected = unionSelected(selectedMcpServers, conditionValuesFor('MCP_SERVER'));
  const agentSelected = unionSelected(selectedAgentServers, conditionValuesFor('AGENT'));
  const llmSelected = unionSelected(selectedBrowserLlms, conditionValuesFor('LLM'));

  const mcpOptions = isAtlas
    ? sortSelectedFirst(withMissingSelected(mcpServers || [], mcpSelected), selectedMcpServers)
    : sortSelectedFirst(
      withMissingSelected(isBlockMode ? (mcpServers || []).map((s) => ({ ...s, disabled: !s.isInline })) : (mcpServers || []), mcpSelected),
      selectedMcpServers
    );
  const agentOptions = isAtlas
    ? sortSelectedFirst(withMissingSelected(agentServers || [], agentSelected), selectedAgentServers)
    : sortSelectedFirst(
      withMissingSelected(isBlockMode ? (agentServers || []).map((s) => ({ ...s, disabled: !s.isInline })) : (agentServers || []), agentSelected),
      selectedAgentServers
    );
  const llmOptions = isAtlas
    ? sortSelectedFirst(withMissingSelected(browserLlmServers || [], llmSelected), selectedBrowserLlms)
    : sortSelectedFirst(
      withMissingSelected(isBlockMode ? (browserLlmServers || []).map((s) => ({ ...s, disabled: !s.isInline })) : (browserLlmServers || []), llmSelected),
      selectedBrowserLlms
    );

  const getOptionsForType = (type) => {
    switch (type) {
      case 'AGENT': return enrichOptions(agentOptions, 'AI Agent');
      case 'MCP_SERVER': return enrichOptions(mcpOptions, 'MCP Server');
      case 'LLM': return enrichOptions(llmOptions, 'LLM');
      default: return [];
    }
  };

  usePruneStaleConditionValues(
    isAtlas,
    agentOptions.length + mcpOptions.length + llmOptions.length > 0,
    agenticConditions,
    agenticDispatch,
    {
      AGENT: new Set(agentOptions.map((o) => o.value)),
      MCP_SERVER: new Set(mcpOptions.map((o) => o.value)),
      LLM: new Set(llmOptions.map((o) => o.value)),
    }
  );

  const agenticTypeOptions = [
    { label: `${agentOptions.length > 1 ? 'AI Agents' : 'AI Agent'} [${agentOptions.length}]`, value: 'AGENT' },
    { label: `${mcpOptions.length > 1 ? 'MCP Servers' : 'MCP Server'} [${mcpOptions.length}]`, value: 'MCP_SERVER' },
    { label: `LLM${llmOptions.length > 1 ? 's' : ''} [${llmOptions.length}]`, value: 'LLM' },
  ];

  const agenticNegationProps = (type) => {
    switch (type) {
      case 'AGENT': return { negated: negatedAgentServers, onToggle: setNegatedAgentServers };
      case 'MCP_SERVER': return { negated: negatedMcpServers, onToggle: setNegatedMcpServers };
      case 'LLM': return { negated: negatedLlmServers, onToggle: setNegatedLlmServers };
      default: return null;
    }
  };

  const hasIncompatibleServers = isBlockMode && !isAtlas && (
    (mcpServers || []).some((s) => !s.isInline)
    || (agentServers || []).some((s) => !s.isInline)
    || (browserLlmServers || []).some((s) => !s.isInline)
  );

  useEffect(() => {
    if (!isBlockMode || isAtlas) return;
    if (!(mcpServers?.length || agentServers?.length || browserLlmServers?.length)) return;
    const keepIfCustomOrInline = (val, list) => {
      if (val === ALL_VALUES_SENTINEL) return true;
      const found = (list || []).find((s) => s.value === val);
      if (!found) return true;
      return !!found.isInline;
    };
    if (selectedMcpServers?.length > 0) {
      const compatible = selectedMcpServers.filter((val) => keepIfCustomOrInline(val, mcpServers));
      if (compatible.length !== selectedMcpServers.length) setSelectedMcpServers(compatible);
    }
    if (selectedAgentServers?.length > 0) {
      const compatible = selectedAgentServers.filter((val) => keepIfCustomOrInline(val, agentServers));
      if (compatible.length !== selectedAgentServers.length) setSelectedAgentServers(compatible);
    }
    if (selectedBrowserLlms?.length > 0) {
      const compatible = selectedBrowserLlms.filter((val) => keepIfCustomOrInline(val, browserLlmServers));
      if (compatible.length !== selectedBrowserLlms.length) setSelectedBrowserLlms(compatible);
    }
  }, [policyBehaviour, mcpServers?.length, agentServers?.length, browserLlmServers?.length]);

  return (
    <Box>
      <ConditionRows
        conditions={agenticConditions}
        typeOptions={agenticTypeOptions}
        dispatch={agenticDispatch}
        operator="OR"
        showError={showConditionError}
        getNegationProps={agenticNegationProps}
        getOptionsForType={getOptionsForType}
        allowCustomValues
      />
      {hasIncompatibleServers ? (
        <Banner tone="info">
          Some agentic assets are disabled. Block mode requires servers running in inline (sync) mode.
        </Banner>
      ) : null}
    </Box>
  );
}

/** Count rows for “all assets” help text — same grouping as the picker. */
export function buildAssetCountItems({ mcpServers, agentServers, browserLlmServers, policyBehaviour }) {
  const isBlockMode = policyBehaviour === 'block';
  const isAtlas = isEndpointSecurityCategory();
  const enrichOptions = (options, assetType) =>
    (options || []).map((opt) => {
      const svc = stripTypePrefix(opt.label);
      return { ...opt, label: formatDisplayName(svc), media: <AssetIcon type={assetType} assetTagValue={svc} size={16} /> };
    }).sort((a, b) => a.label.localeCompare(b.label));

  const compatibleMcp = isBlockMode ? (mcpServers || []).filter((s) => s.isInline) : (mcpServers || []);
  const compatibleAgent = isBlockMode ? (agentServers || []).filter((s) => s.isInline) : (agentServers || []);
  const compatibleLlm = isBlockMode ? (browserLlmServers || []).filter((s) => s.isInline) : (browserLlmServers || []);

  return {
    mcpCountItems: enrichOptions(isAtlas ? (mcpServers || []) : compatibleMcp, 'MCP Server'),
    agentCountItems: enrichOptions(isAtlas ? (agentServers || []) : compatibleAgent, 'AI Agent'),
    llmCountItems: enrichOptions(isAtlas ? (browserLlmServers || []) : compatibleLlm, 'LLM'),
  };
}
