const TYPE_TAG_KEYS = { MCP_SERVER: 'mcp-server', GEN_AI: 'gen-ai', BROWSER_LLM: 'browser-llm' };
const ASSET_TAG_KEYS = { MCP_CLIENT: 'mcp-client', AI_AGENT: 'ai-agent', BROWSER_LLM_AGENT: 'browser-llm-agent' };
const SKILL_TAG_KEY = 'skill';

const NOT_ATTACHED_VALUE = 'not-attached';
const CLIENT_TYPES = { LLM: 'LLM', AI_AGENT: 'AI Agent', MCP_SERVER: 'MCP Server', SKILL: 'Skill', PLUGIN: 'Plugin', SAAS_AGENT: 'SaaS Agent' };
const SAAS_AGENT_TAG_KEY = 'saas-agent';
const ROW_TYPES = { AGENT: 'agent', SERVICE: 'service', SKILL: 'skill', PLUGIN: 'plugin' };
const TYPE_TAG_TO_DISPLAY = {
    [TYPE_TAG_KEYS.MCP_SERVER]: CLIENT_TYPES.MCP_SERVER,
    [TYPE_TAG_KEYS.GEN_AI]: CLIENT_TYPES.AI_AGENT,
    [TYPE_TAG_KEYS.BROWSER_LLM]: CLIENT_TYPES.LLM,
};

// Known clients: keyword -> { displayName, domain, agentType, variants }
// agentType is used to infer the type for agent rows (not from tags).
// variants (agent entries only) lists every raw ai-agent tag value that should collapse into this
// entry — e.g. all Claude CLI installs report different tag values depending on config source.
const KNOWN_CLIENTS = {
    claude: { displayName: 'Claude', domain: 'claude.ai', agentType: CLIENT_TYPES.AI_AGENT },
    claude1: { displayName: 'Claude Desktop', domain: 'claude.ai', agentType: CLIENT_TYPES.AI_AGENT, variants: ['claude-desktop', 'claude-app'] },
    claude2: {
        displayName: 'Claude CLI', domain: 'claude.ai', agentType: CLIENT_TYPES.AI_AGENT,
        variants: ['claude', 'claudecli', 'claude-cli', 'claude-cli-user', 'claude-cli-project', 'claude-cli-local', 'claude-cli-enterprise', 'claude-plugin', 'claude-code'],
    },
    claude_cowork: { displayName: 'Claude Cowork', domain: 'claude.ai', agentType: CLIENT_TYPES.AI_AGENT },
    // Claude inference hooks name the host by app ({user}.ai-agent.cowork), not by the claude_cowork tag.
    cowork: { displayName: 'Claude Cowork', domain: 'claude.ai', agentType: CLIENT_TYPES.AI_AGENT },
    // Tag as documented in the Tool Tags Mapping (Atlas) Notion doc — appears to be a typo for
    // "anthropic.com" upstream; kept verbatim since matching must be exact against the raw tag.
    claude3: { displayName: 'Claude Compliance', domain: 'anthropic.com', agentType: CLIENT_TYPES.AI_AGENT, variants: ['anthrophic.com'] },
    chatgpt: { displayName: 'ChatGPT', domain: 'openai.com', agentType: CLIENT_TYPES.AI_AGENT },
    openai: { displayName: 'OpenAI', domain: 'openai.com', agentType: CLIENT_TYPES.AI_AGENT },
    gpt: { displayName: 'GPT', domain: 'openai.com', agentType: CLIENT_TYPES.LLM },
    codex: { displayName: 'Codex', domain: 'openai.com', agentType: CLIENT_TYPES.AI_AGENT },
    codex1: { displayName: 'Codex CLI', domain: 'openai.com', agentType: CLIENT_TYPES.AI_AGENT, variants: ['codex-cli', 'codexcli'] },
    codex2: { displayName: 'Codex Desktop', domain: 'openai.com', agentType: CLIENT_TYPES.AI_AGENT, variants: ['codex-desktop'] },
    gemini: { displayName: 'Gemini', domain: 'gemini.google.com', agentType: CLIENT_TYPES.LLM },
    geminicli: { displayName: 'Gemini CLI', domain: 'gemini.google.com', agentType: CLIENT_TYPES.AI_AGENT, variants: ['geminicli', 'gemini-cli', 'gemini_cli'] },
    copilot: { displayName: 'Copilot', domain: 'copilot.microsoft.com', agentType: CLIENT_TYPES.AI_AGENT },
    githubcopilot: { displayName: 'GitHub Copilot', domain: 'github.com', agentType: CLIENT_TYPES.AI_AGENT, variants: ['github-copilot'] },
    vscopilot: { displayName: 'Visual Studio Copilot', domain: 'visualstudio.microsoft.com', agentType: CLIENT_TYPES.AI_AGENT, variants: ['visual-studio-copilot'] },
    cursor: { displayName: 'Cursor', domain: 'cursor.com', agentType: CLIENT_TYPES.AI_AGENT },
    grok: { displayName: 'Grok', domain: 'x.ai', agentType: CLIENT_TYPES.AI_AGENT },
    grokbot: { displayName: 'Grok Bot', domain: 'x.ai', agentType: CLIENT_TYPES.AI_AGENT, variants: ['grok-bot'] },
    cody: { displayName: 'Cody', domain: 'sourcegraph.com', agentType: CLIENT_TYPES.AI_AGENT },
    windsurf: { displayName: 'Windsurf', domain: 'codeium.com', agentType: CLIENT_TYPES.AI_AGENT },
    codeium: { displayName: 'Codeium', domain: 'codeium.com', agentType: CLIENT_TYPES.AI_AGENT },
    tabnine: { displayName: 'Tabnine', domain: 'tabnine.com', agentType: CLIENT_TYPES.AI_AGENT },
    github: { displayName: 'GitHub', domain: 'github.com', agentType: CLIENT_TYPES.AI_AGENT },
    githubcli: { displayName: 'GitHub CLI', domain: 'github.com', agentType: CLIENT_TYPES.AI_AGENT, variants: ['github-cli'] },
    vscode: { displayName: 'VS Code', domain: 'code.visualstudio.com', agentType: CLIENT_TYPES.AI_AGENT },
    kirocli: { displayName: 'Kiro CLI', domain: 'kiro.dev', agentType: CLIENT_TYPES.AI_AGENT },
    kiroide: { displayName: 'Kiro IDE', domain: 'kiro.dev', agentType: CLIENT_TYPES.AI_AGENT },
    slack: { displayName: 'Slack', domain: 'slack.com', agentType: CLIENT_TYPES.AI_AGENT },
    notion: { displayName: 'Notion', domain: 'notion.so', agentType: CLIENT_TYPES.AI_AGENT },
    figma: { displayName: 'Figma', domain: 'figma.com', agentType: CLIENT_TYPES.AI_AGENT },
    stripe: { displayName: 'Stripe', domain: 'stripe.com', agentType: CLIENT_TYPES.MCP_SERVER },
    aws: { displayName: 'AWS', domain: 'aws.amazon.com', agentType: CLIENT_TYPES.MCP_SERVER },
    azure: { displayName: 'Azure', domain: 'azure.microsoft.com', agentType: CLIENT_TYPES.MCP_SERVER },
    playwright: { displayName: 'Playwright', domain: 'playwright.dev', agentType: CLIENT_TYPES.MCP_SERVER },
    postgres: { displayName: 'Postgres', domain: 'postgresql.org', agentType: CLIENT_TYPES.MCP_SERVER },
    atlassian: { displayName: 'Atlassian', domain: 'atlassian.net', agentType: CLIENT_TYPES.MCP_SERVER },
    docker: { displayName: 'Docker', domain: 'docker.com', agentType: CLIENT_TYPES.MCP_SERVER },
    google: { displayName: 'Google', domain: 'google.com', agentType: CLIENT_TYPES.AI_AGENT },
    vs: { displayName: 'VS Code', domain: 'code.visualstudio.com', agentType: CLIENT_TYPES.AI_AGENT }, // for VS Code
    antigravity: { displayName: 'Antigravity', domain: 'antigravity.google', agentType: CLIENT_TYPES.AI_AGENT },
    litellm: { displayName: 'LiteLLM', domain: 'litellm.ai', agentType: CLIENT_TYPES.AI_AGENT },
    filesystem: { displayName: 'Filesystem', domain: 'filesystem', agentType: CLIENT_TYPES.MCP_SERVER },
    universal: { displayName: 'Universal', domain: 'universal', agentType: CLIENT_TYPES.MCP_SERVER },
};

// Raw wire-level ai-agent tag value -> canonical KNOWN_CLIENTS key, built from each entry's
// `variants` list. Single source of truth: add a variant above and both display formatting
// (findClientInfo/formatDisplayName) and grouping/enforcement callers pick it up automatically.
const CLIENT_TAG_ALIASES = Object.entries(KNOWN_CLIENTS).reduce((acc, [key, info]) => {
    (info.variants || []).forEach((variant) => { acc[variant] = key; });
    return acc;
}, {});

// Every raw wire-level tag value a canonical agent key aliases (identity if it has no variants).
const getClientTagVariants = (canonicalKey) => {
    const variants = KNOWN_CLIENTS[canonicalKey]?.variants;
    return variants?.length > 0 ? variants : [canonicalKey];
};

// Canonical KNOWN_CLIENTS key for a raw wire-level tag value (identity if not an aliased variant).
const resolveClientKey = (rawValue) => CLIENT_TAG_ALIASES[rawValue] ?? rawValue;

// Exact match only: the tag must be a known AI agent key or one of its variants.
const isKnownAiAgentTag = (tag) => KNOWN_CLIENTS[resolveClientKey(tag?.toLowerCase())]?.agentType === CLIENT_TYPES.AI_AGENT;

const findClientInfo = (tagValue) => {
    if (!tagValue) return null;
    const lower = tagValue.toLowerCase();
    const parts = lower.split(/[-_\s]+/);
    
    for (const part of parts) {
        if (KNOWN_CLIENTS[part]) return { ...KNOWN_CLIENTS[part], keyword: part };
    }
    for (const [key, info] of Object.entries(KNOWN_CLIENTS)) {
        if (lower.includes(key)) return { ...info, keyword: key };
    }
    return null;
};

const capitalizeWord = (w) => w.toLowerCase() === 'cli' || w.toLowerCase() === 'mcp' ? w.toUpperCase() : w.charAt(0).toUpperCase() + w.slice(1).toLowerCase();

const formatDisplayName = (tagValue) => {
    if (!tagValue) return 'Unknown';
    // Domain-style names (contain dots) are returned as-is to avoid mangling
    // e.g. "mcp.notion.com" stays "mcp.notion.com", "api.github.com" stays "api.github.com"
    if (tagValue.includes('.')) return tagValue;
    const info = findClientInfo(tagValue);
    if (!info) {
        return tagValue.split(/[-_\s]+/).map(capitalizeWord).join(' ');
    }
    const idx = tagValue.toLowerCase().indexOf(info.keyword);
    const before = tagValue.substring(0, idx).split(/[-_\s]+/).filter(w => w).map(capitalizeWord).join(' ');
    const after = tagValue.substring(idx + info.keyword.length).split(/[-_\s]+/).filter(w => w).map(capitalizeWord).join(' ');
    return [before, info.displayName, after].filter(p => p).join(' ');
};

const getDomainForFavicon = (tagValue) => findClientInfo(tagValue)?.domain || null;

/** Display name for Common MCP Servers list: "Playwright MCP Server", "Slack MCP Server", etc. */
const getMcpServerDisplayName = (domain) => {
    if (!domain) return 'Unknown MCP Server';
    const info = findClientInfo(domain);
    if (info) return `${info.displayName} MCP Server`;
    const parts = domain.split('.');
    const brand = (parts[0] === 'api' && parts.length > 1) ? parts[1] : (parts[0] || domain);
    return `${formatDisplayName(brand)} MCP Server`;
};

/** Friendly name for Common LLMs list: "ChatGPT", "Gemini", "Grok", etc. */
const getFriendlyLlmName = (domain) => {
    if (!domain) return 'Unknown';
    const info = findClientInfo(domain);
    if (info) return info.displayName;
    const first = domain.split('.')[0];
    return formatDisplayName(first || domain);
};

// Normalizes both raw tag objects ({keyName, value}) and formatted strings ('key=value') to objects.
const normalizeEnvType = (envType) => {
    if (!Array.isArray(envType) || envType.length === 0) return [];
    if (typeof envType[0] === 'string') {
        return envType.map(t => {
            const eq = t.indexOf('=');
            return eq >= 0 ? { keyName: t.slice(0, eq), value: t.slice(eq + 1) } : { keyName: t, value: '' };
        });
    }
    return envType;
};

// Plugins get their own collection, named <device>.<agentName>.<pluginName> — the same shape an MCP
// server uses, so the agent-plugin tag is what tells them apart.
// Twin of AgenticObserveUtil.isPluginCollection/getPluginName.
const AGENT_PLUGIN_TAG_KEY = 'agent-plugin';
const PLUGIN_NAME_TAG_KEY = 'plugin-name';

const findTagValue = (envType, keyName) => {
    const tags = normalizeEnvType(envType);
    return tags.find((tag) => tag.keyName === keyName)?.value || null;
};

const isPluginCollection = (collection) => {
    const envType = collection?.envTypeOriginal || collection?.envType;
    return normalizeEnvType(envType).some((tag) => tag.keyName === AGENT_PLUGIN_TAG_KEY);
};

const getPluginNameForCollection = (collection) => {
    if (!isPluginCollection(collection)) return null;
    const envType = collection?.envTypeOriginal || collection?.envType;
    return findTagValue(envType, PLUGIN_NAME_TAG_KEY)
        || collection?.serviceName
        || null;
};

const getTypeFromTags = (envType) => {
    const tags = normalizeEnvType(envType);
    if (tags.length === 0) return CLIENT_TYPES.MCP_SERVER;
    if (tags.some(tag => tag.keyName === SAAS_AGENT_TAG_KEY)) return CLIENT_TYPES.SAAS_AGENT;
    const hasSkill = tags.some(tag => tag.keyName === SKILL_TAG_KEY);
    const hasAiAgent = tags.some(tag => tag.keyName === ASSET_TAG_KEYS.AI_AGENT && tag.value !== NOT_ATTACHED_VALUE);
    const hasMcpServer = tags.some(tag => tag.keyName === TYPE_TAG_KEYS.MCP_SERVER);
    if (hasSkill && !hasAiAgent && !hasMcpServer) return CLIENT_TYPES.SKILL;
    for (const tag of tags) {
        if (tag.keyName && TYPE_TAG_TO_DISPLAY[tag.keyName]) return TYPE_TAG_TO_DISPLAY[tag.keyName];
    }
    return CLIENT_TYPES.MCP_SERVER;
};

const findAssetTag = (envType) => {
    if (!Array.isArray(envType)) return null;
    const keys = Object.values(ASSET_TAG_KEYS);
    for (const tag of envType) {
        if (tag.keyName && keys.includes(tag.keyName) && tag.value !== NOT_ATTACHED_VALUE) {
            return { keyName: tag.keyName, value: tag.value };
        }
    }
    return null;
};

const findTypeTag = (envType) => {
    if (!Array.isArray(envType)) return null;
    const keys = Object.values(TYPE_TAG_KEYS);
    for (const tag of envType) {
        if (tag.keyName && keys.includes(tag.keyName)) return { keyName: tag.keyName, value: tag.value };
    }
    return null;
};

// True if the collection carries an explicit browser-llm tag, regardless of what other
// type/asset tags (gen-ai, ai-agent, browser-llm-agent) are also present or their order.
const hasBrowserLlmTag = (envType) =>
    Array.isArray(envType) && envType.some((tag) => tag.keyName === TYPE_TAG_KEYS.BROWSER_LLM);

// Get agent type from tag value using KNOWN_CLIENTS map (for agent rows)
const getAgentTypeFromValue = (tagValue) => {
    const info = findClientInfo(tagValue);
    return info?.agentType || CLIENT_TYPES.AI_AGENT;
};

/**
 * Agentic asset category for inventory tree rows (AI Agent / MCP Server / LLM / Skill).
 * Uses raw envType when present, else formatted envType strings from table data.
 */
const getAgenticCategoryLabel = (collection) => {
    // Before tags: a plugin collection also carries mcp-client/ai-agent naming its host agent.
    if (getPluginNameForCollection(collection)) return CLIENT_TYPES.PLUGIN;
    const raw = collection?.envTypeOriginal;
    if (Array.isArray(raw) && raw.length > 0) return getTypeFromTags(raw);
    if (Array.isArray(collection?.skills) && collection.skills.length > 0) return CLIENT_TYPES.SKILL;
    const envArr = collection?.envType;
    if (Array.isArray(envArr) && envArr.length > 0) return getTypeFromTags(envArr);
    return CLIENT_TYPES.MCP_SERVER;
};

// Keep in sync with accountTypeTagKeys in guardrails-service validator. Note that
// ai-agent-account-type is excluded on purpose: it holds the CLI's subscription plan
// tier (go, plus, team, ...), not account ownership.
const PERSONAL_ACCOUNT_TAG_KEYS = ['browser-llm-account-type', 'login-user-email-type'];

const hasPersonalAccountTag = (envType) => {
    if (!Array.isArray(envType)) return false;
    return envType.some((tag) => {
        if (typeof tag === 'string') {
            return PERSONAL_ACCOUNT_TAG_KEYS.some((key) => tag === `${key}=personal`);
        }
        return PERSONAL_ACCOUNT_TAG_KEYS.includes(tag.keyName) && tag.value === 'personal';
    });
};

const LOCAL_MCP_SERVER_TAG_KEY = 'local-mcp-server';

const hasLocalMcpServerTag = (envType) => {
    if (!Array.isArray(envType)) return false;
    return envType.some((tag) => {
        if (typeof tag === 'string') {
            return tag === LOCAL_MCP_SERVER_TAG_KEY || tag.startsWith(`${LOCAL_MCP_SERVER_TAG_KEY}=`);
        }
        return tag.keyName === LOCAL_MCP_SERVER_TAG_KEY;
    });
};

const hasMisconfiguredConfigTag = (envType) => {
    if (!Array.isArray(envType)) return false;
    return envType.some((tag) => {
        if (typeof tag === 'string') {
            return tag === 'misconfigured-config=true';
        }
        return (tag.keyName === 'misconfigured-config' || tag.key === 'misconfigured-config') && tag.value === 'true';
    });
};

const isNotAttachedHostName = (hostName) => !!hostName && hostName.includes(NOT_ATTACHED_VALUE);

export {
    formatDisplayName,
    getDomainForFavicon,
    getMcpServerDisplayName,
    getFriendlyLlmName,
    getTypeFromTags,
    getPluginNameForCollection,
    findAssetTag,
    findTypeTag,
    hasBrowserLlmTag,
    getAgentTypeFromValue,
    getAgenticCategoryLabel,
    CLIENT_TAG_ALIASES,
    getClientTagVariants,
    resolveClientKey,
    hasPersonalAccountTag,
    hasLocalMcpServerTag,
    hasMisconfiguredConfigTag,
    isNotAttachedHostName,
    NOT_ATTACHED_VALUE,
    CLIENT_TYPES,
    TYPE_TAG_KEYS,
    ASSET_TAG_KEYS,
    SKILL_TAG_KEY,
    ROW_TYPES,
    isKnownAiAgentTag
};
export default formatDisplayName;
