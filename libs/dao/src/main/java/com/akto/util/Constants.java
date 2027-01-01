package com.akto.util;

import java.util.HashMap;

import org.apache.commons.lang3.StringUtils;

import com.akto.dto.agents.Model;
import com.akto.dto.agents.ModelType;

public class Constants {
    private Constants() {}

    public static final String ID = "_id";

    public static final String TIMESTAMP = "timestamp";

    public static final String AWS_REGION = "AWS_REGION";
    public static final String AKTO_THREAT_PROTECTION_BACKEND_HOST = "tbs.akto.io";
    public static final String AKTO_THREAT_DETECTION_CACHE_PREFIX = "akto:threat:schema:";

    // IP API ratelimit cache keys
    public static final String RATE_LIMIT_CACHE_PREFIX = "ratelimit:";
    public static final String API_RATE_LIMIT_CONFIDENCE = "rateLimitConfidence";
    public static final String API_RATE_LIMIT_MITIGATION = "mitigation";
    public static final int RATE_LIMIT_UNLIMITED_REQUESTS = -1;
    public static final String P50_CACHE_KEY = "p50";
    public static final String P75_CACHE_KEY = "p75";
    public static final String P90_CACHE_KEY = "p90";
    public static final String MAX_REQUESTS_CACHE_KEY= "max_requests";

    // Threat module constants
    public static final String THREAT_PROTECTION_SUCCESSFUL_EXPLOIT_CATEGORY = "SuccessfulExploit";
    public static final String THREAT_PROTECTION_IGNORED_EVENTS_CATEGORY = "IgnoredEvent";

    public static final String AWS_ACCOUNT_ID = "AWS_ACCOUNT_ID";

    public static final int ONE_MONTH_TIMESTAMP = (60 * 60 * 24 * 30) ;

    public static final int ONE_DAY_TIMESTAMP = ( 60 * 60 * 24 );

    public static final int TWO_HOURS_TIMESTAMP = ( 60 * 60 * 2 );

    public static final int FOUR_HOURS_TIMESTAMP = ( 60 * 60 * 4 );
    public static final String ONBOARDING_DEMO_TEST = "Onboarding demo test";

    public static final String AKTO_IGNORE_FLAG = "x-akto-ignore";
    public static final String AKTO_ATTACH_FILE = "x-akto-attach-file";
    public static final String AKTO_TOKEN_KEY = "x-akto-key";
    public static final String AKTO_NODE_ID = "x-akto-node";
    public static final String AKTO_REMOVE_AUTH= "x-akto-remove-auth";
    public static final String AKTO_DECRYPT_HEADER= "x-akto-decode";
    // test role of a request mini-testing sends for the dashboard; mini-testing applies the role and removes the header
    public static final String AKTO_TEST_ROLE_ID_HEADER = "x-akto-test-role-id";
    // response header carrying the auth headers mini-testing applied for that role back to the dashboard
    public static final String AKTO_APPLIED_AUTH_HEADER = "x-akto-applied-auth";

    public static final String LOCAL_KAFKA_BROKER_URL = System.getenv("KAFKA_BROKER_URL") != null ? System.getenv("KAFKA_BROKER_URL") : "localhost:29092"; // run kafka process with name kafka1 in docker
    public static final String TEST_RESULTS_TOPIC_NAME = "akto.test.messages";
    public static final String AKTO_KAFKA_GROUP_ID_CONFIG =  "testing-group";
    public static final int AKTO_KAFKA_MAX_POLL_RECORDS_CONFIG = 1; // read one message at a time
    public static final String TESTING_STATE_FOLDER_PATH = System.getenv("TESTING_STATE_FOLDER_PATH") != null ? System.getenv("TESTING_STATE_FOLDER_PATH") : "testing-info";
    public static final String TESTING_STATE_FILE_NAME = "testing-state.json";
    public static final boolean IS_NEW_TESTING_ENABLED = (StringUtils.isNotBlank(System.getenv("NEW_TESTING_ENABLED")) && System.getenv("NEW_TESTING_ENABLED").equals("true"));
    public static final boolean KAFKA_DEBUG_MODE = (StringUtils.isNotBlank(System.getenv("KAFKA_DEBUG_MODE")) && System.getenv("KAFKA_DEBUG_MODE").equals("true"));
    public static final int MAX_REQUEST_TIMEOUT = StringUtils.isNotBlank(System.getenv("MAX_REQUEST_TIMEOUT")) ? Integer.parseInt(System.getenv("MAX_REQUEST_TIMEOUT")) : 15000;
    public static final int LINGER_MS_KAFKA = StringUtils.isNotBlank(System.getenv("LINGER_MS_KAFKA")) ?  Integer.parseInt(System.getenv("LINGER_MS_KAFKA")) : 10000;
    public static final int MAX_WAIT_FOR_SLEEP = 60; // 1 minute
    public static final String UNDERSCORE = "_";
    public static final String AKTO_AGENT_NAME = "AKTO-AI-agents";
    public static final Model AKTO_AGENT_MODEL = new Model(AKTO_AGENT_NAME, ModelType.AZURE_OPENAI, new HashMap<>());
    public static final String AGENT_BASE_URL = StringUtils.isNotBlank(System.getenv("AGENT_BASE_URL")) ? System.getenv("AGENT_BASE_URL") : "http://localhost:5500";
    // smart testing service (POST /pentest, /verify): the same service mini-testing calls
    public static final String AUTOMATED_AGENT_BASE_URL = StringUtils.isNotBlank(System.getenv("AUTOMATED_AGENT_BASE_URL")) ? System.getenv("AUTOMATED_AGENT_BASE_URL") : "http://localhost:8000";
    public static final String AKTO_AGENT_CONVERSATIONS= "x-agent-conversations";

    public final static String _AKTO = "AKTO";

    public final static String DEFAULT_AKTO_DASHBOARD_URL = "https://app.akto.io";
    /** .default's consent covers every permission configured on the app registration, not just this resource; combining with a named scope errors AADSTS70011. */
    public final static String SCOPE_COPILOT_STUDIO_MULTI_ENV = "https://service.powerapps.com//.default offline_access";
    // Single-resource scope for the refresh_token grant to call the inventory API — a token request can't span resources like /authorize can.
    public final static String SCOPE_COPILOT_STUDIO_INVENTORY = "https://api.powerplatform.com/.default offline_access";
    public static final String AKTO_DISCOVERED_APIS_COLLECTION = "shadow_apis";
    public static final String AKTO_MCP_SERVER_TAG = "mcp-server";
    public static final String AKTO_MCP_SERVER_TYPE_TAG = "mcp-server-type";
    public static final String AKTO_MALICIOUS_MCP_SERVER_TAG = "malicious-mcp-server";
    public static final String AKTO_DAST_TAG = "dast";
    public static final String AKTO_COPILOT_BOT_SCHEMA_TAG = "bot-schemaname";
    public static final String AKTO_COPILOT_BOT_NAME_TAG = "bot-name";
    public static final String AKTO_COPILOT_BOT_ENVIRONMENT_TAG = "bot-environment-id";
    public static final String AKTO_COPILOT_BOT_ENVIRONMENT_NAME_TAG = "bot-environment-name";
    public static final String AKTO_COPILOT_BOT_PUBLISHED_STATE_TAG = "bot-published-state";
    public static final String AKTO_COPILOT_SOURCE_VALUE = "COPILOT_STUDIO";
    public static final String AKTO_COPILOT_CONVERSATION_URL_PREFIX = "/copilot/conversation";
    public static final String COPILOT_STUDIO_AI_AGENT_NAME = "copilot-studio";
    public static final String AKTO_COPILOT_INVENTORY_TAG = "copilot-inventory";
    /** Set only on the resolved owner's own sample/collection, to drive an "Owner" badge. */
    public static final String AKTO_AI_AGENT_OWNER_TAG = "agent-owner";
    public static final String AKTO_GEN_AI_TAG = "gen-ai";
    // Set by the endpoint agent's local LLM port scan on each model it reports; value = the app
    // serving it (ollama, lm-studio, llama.cpp, ...). Marks the collection as a local model server.
    public static final String AKTO_LLM_APP_TAG = "llm-app";
    public static final String AKTO_AGENT_PROXY_TAG = "agent-proxy";
    public static final String AKTO_GUARD_RAIL_TAG = "guard-rail";
    public static final String AKTO_BROWSER_LLM_TAG = "browser-llm";
    public static final String AKTO_MCP_CLIENT_TAG = "mcp-client";
    public static final String AKTO_AI_AGENT_TAG = "ai-agent";
    /**
     * Marks a collection whose service was seen CALLING an AI asset, written by mini-runtime on
     * outbound traffic.
     *
     * Deliberately not AKTO_AI_AGENT_TAG ("ai-agent"): that names the agent itself, which is the
     * opposite side of the call.
     */
    public static final String AKTO_AI_AGENT_CALLER_TAG = "ai-agent-caller";
    public static final String AKTO_BROWSER_LLM_AGENT_TAG = "browser-llm-agent";
    public static final String AKTO_SKILL_TAG = "skill";
    public static final String AKTO_SAAS_AGENT_TAG = "saas-agent";

    public static final String AKTO_AGENT_PLUGIN_TAG = "agent-plugin";
    public static final String AKTO_PLUGIN_NAME_TAG = "plugin-name";
    public static final String AKTO_PLUGIN_VERSION_TAG = "plugin-version";
    public static final String AKTO_PLUGIN_SCOPE_TAG = "plugin-scope";
    public static final String AKTO_PLUGIN_STATUS_TAG = "plugin-status";
    public static final String AKTO_PLUGIN_MARKETPLACE_TAG = "plugin-marketplace";
    public static final String AKTO_GUARDRAIL_MODE = "mode";
    public static final String AKTO_GUARDRAIL_MODE_INLINE = "inline";
    public static final String AKTO_GUARDRAIL_MODE_OBSERVE = "observe";
    public static final String AKTO_MCP_TOOLS_TAG = "mcp-tool";
    public static final String AKTO_MCP_RESOURCES_TAG = "mcp-resource";
    public static final String AKTO_MCP_PROMPTS_TAG = "mcp-prompt";
    public static final String AKTO_MCP_TOOL = "TOOL";
    public static final String AKTO_MCP_RESOURCE = "RESOURCE";
    public static final String AKTO_MCP_PROMPT = "PROMPT";
    public static final String AKTO_MCP_SERVER = "SERVER";
    public static final String STATUS_PENDING = "Pending";
    /** Masked secret placeholder in dashboard JSON (e.g. Jira/Okta integration fetch) and similar UI. */
    public static final String ASTERISK = "**********************";
    public static final String AKTO_MCP_SERVER_URL = StringUtils.isNotBlank(System.getenv("AKTO_MCP_SERVER_URL")) ? System.getenv("AKTO_MCP_SERVER_URL") : "http://localhost:5500";
    public static final String HOST_HEADER = "Host";
    public static final String AKTO_ENDPOINT_SOURCE_TAG = "source";
    public static final String AKTO_ENDPOINT_SOURCE_VALUE = "ENDPOINT";
    public static final String AKTO_ENV_TYPE_TAG = "envType";
    public static final String AKTO_WIZ_SOURCE_VALUE = "wiz";
    public static final String FAVICON_SOURCE_URL ="https://t0.gstatic.com/faviconV2?client=SOCIAL&type=FAVICON&fallback_opts=TYPE,SIZE,URL&url=https://";

    public static final String LFI_OS_FILES_DATA = "/lfi-os-files.data";
    public static final String OS_COMMAND_INJECTION_DATA = "/os-command-injection.data";
    public static final String SSRF_DATA = "/ssrf.data";

}
