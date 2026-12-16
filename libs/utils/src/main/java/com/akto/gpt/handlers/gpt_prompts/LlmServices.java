package com.akto.gpt.handlers.gpt_prompts;

/**
 * Service keys (llm_service_config) and model categories (agent_models, Agents page) of the LLM features.
 * A new feature adds its service key here and maps it to a category in {@link LlmServiceChains}.
 */
public final class LlmServices {

    private LlmServices() {}

    // Service keys
    public static final String ASK_AKTO_TILES = "ask-akto-tiles";
    public static final String INSIGHTS_OVERVIEW = "insights-overview";
    public static final String ARGUS_INSIGHT_CARDS = "argus-insight-cards";
    public static final String ARGUS_ATTACK_FLOW = "argus-attack-flow";
    public static final String QUERY_TOPIC = "query-topic";
    public static final String AGENT_DOMAIN = "agent-domain";
    public static final String TOOL_CAPABILITY = "tool-capability";
    public static final String FALSE_POSITIVE_VERIFICATION = "false-positive-verification";
    public static final String VULNERABILITY_ANALYSIS = "vulnerability-analysis";
    public static final String TEST_EDITOR = "test-editor";
    public static final String GUARDRAIL_COMPLIANCE = "guardrail-compliance";
    public static final String GUARDRAIL_SUGGESTION = "guardrail-suggestion";
    public static final String AGENT_GUARD_LABELING = "agent-guard-labeling";
    public static final String MCP_TOOL_MALICIOUSNESS = "mcp-tool-maliciousness";
    public static final String CONVERSATION_CONTINUITY = "conversation-continuity";
    public static final String PROMPT_HARDENING = "prompt-hardening";

    // Categories
    public static final String CATEGORY_ASK_AKTO = "ask-akto";
    public static final String CATEGORY_INSIGHTS_ANALYSIS = "insights-analysis";
    public static final String CATEGORY_GUARDRAILS = "guardrails";
    public static final String CATEGORY_RED_TEAMING = "red-teaming";

    // Features with their own model on the Agents page (agent_models name), used ahead of their category's
    public static final String FEATURE_ASK_AKTO_SUGGESTIONS = "ask-akto-suggestions";
    public static final String FEATURE_INSIGHTS_NARRATIVES = "insights-narratives";
    public static final String FEATURE_ACTIVITY_SUMMARIES = "activity-summaries";
    public static final String FEATURE_TEST_EDITOR = "test-editor";
    public static final String FEATURE_VULNERABILITY_ANALYSIS = "vulnerability-analysis";
    public static final String FEATURE_GUARDRAIL_SUGGESTIONS = "guardrail-suggestions";
    public static final String FEATURE_AGENT_GUARD_LABELLING = "agent-guard-labelling";
    public static final String FEATURE_MCP_TOOL_MALICIOUSNESS = "mcp-tool-maliciousness";
    public static final String FEATURE_CONVERSATION_CONTINUITY = "conversation-continuity";
    public static final String FEATURE_PROMPT_HARDENING = "prompt-hardening";
    // Agent Guard rechecks its blocks on this model, fetched through cyborg's api/fetchAgentModels
    public static final String FEATURE_GUARDRAILS_VALIDATION = "guardrails-validation";
}
