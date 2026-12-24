package com.akto.util;

import org.springframework.util.StringUtils;

public class Constants {
    private Constants() {}

    public static final String ID = "_id";

    public static final String TIMESTAMP = "timestamp";

    public static final String AWS_REGION = "AWS_REGION";

    public static final String AWS_ACCOUNT_ID = "AWS_ACCOUNT_ID";

    public static final int ONE_MONTH_TIMESTAMP = (60 * 60 * 24 * 30) ;

    public static final int ONE_DAY_TIMESTAMP = ( 60 * 60 * 24 );

    public static final int TWO_HOURS_TIMESTAMP = ( 60 * 60 * 2 );

    public static final String AKTO_IGNORE_FLAG = "x-akto-ignore";
    public static final String AKTO_COVERAGE_FLAG = "x-akto-coverage-check";
    public static final String AKTO_ATTACH_FILE = "x-akto-attach-file";
    public static final String AKTO_TOKEN_KEY = "x-akto-key";
    public static final String AKTO_NODE_ID = "x-akto-node";
    public static final String AKTO_REMOVE_AUTH= "x-akto-remove-auth";
    public static final String AKTO_AGENT_CONVERSATIONS= "x-agent-conversations";
    public static final String AKTO_MESSAGE_ID_HEADER = "x-akto-message-id";
    public static final String AKTO_SOURCE_HEADER = "x-akto-source";
    // red teaming: the WS message's collection, so the utility server can find its connection URL
    public static final String AKTO_API_COLLECTION_ID_HEADER = "x-akto-api-collection-id";
    // test role of a request mini-testing sends for the dashboard; mini-testing applies the role and removes the header
    public static final String AKTO_TEST_ROLE_ID_HEADER = "x-akto-test-role-id";
    // response header carrying the auth headers mini-testing applied for that role back to the dashboard
    public static final String AKTO_APPLIED_AUTH_HEADER = "x-akto-applied-auth";
    public static final String AKTO_SOURCE_RED_TEAMING = "red-teaming";

    public static final String LOCAL_KAFKA_BROKER_URL = System.getenv("KAFKA_BROKER_URL") != null ? System.getenv("KAFKA_BROKER_URL") : "localhost:29092"; // run kafka process with name kafka1 in docker
    // Optional per-instance namespace so multiple mini-testing instances can share one Kafka
    // broker, each with its own topic + consumer group. Unset/empty => legacy names (backwards compatible).
    public static final String AKTO_TOPIC_PREFIX = System.getenv("AKTO_TOPIC_PREFIX");
    private static String withTopicPrefix(String base) {
        return (AKTO_TOPIC_PREFIX != null && !AKTO_TOPIC_PREFIX.isEmpty())
                ? AKTO_TOPIC_PREFIX + "." + base
                : base;
    }
    public static final String TEST_RESULTS_TOPIC_NAME = withTopicPrefix("akto.test.messages");
    public static final String AKTO_KAFKA_GROUP_ID_CONFIG = withTopicPrefix("testing-group");

    public static final boolean CONCURRENT_TESTING = (StringUtils.hasLength(System.getenv("CONCURRENT_TESTING")) && System.getenv("CONCURRENT_TESTING").equals("true"));

    public static String getTestResultsTopicName(String runIdentifier) {
        if (CONCURRENT_TESTING && runIdentifier != null && !runIdentifier.isEmpty()) {
            return withTopicPrefix(runIdentifier + ".akto.test.messages");
        }
        return TEST_RESULTS_TOPIC_NAME;
    }

    public static String getKafkaGroupIdConfig(String runIdentifier) {
        if (CONCURRENT_TESTING && runIdentifier != null && !runIdentifier.isEmpty()) {
            return withTopicPrefix(runIdentifier + ".testing-group");
        }
        return AKTO_KAFKA_GROUP_ID_CONFIG;
    }
    public static final int AKTO_KAFKA_MAX_POLL_RECORDS_CONFIG = 1; // read one message at a time
    public static final String TESTING_STATE_FOLDER_PATH = System.getenv("TESTING_STATE_FOLDER_PATH") != null ? System.getenv("TESTING_STATE_FOLDER_PATH") : "testing-info";
    public static final String TESTING_STATE_FILE_NAME = "testing-state.json";
    public static final boolean IS_NEW_TESTING_ENABLED = (StringUtils.hasLength(System.getenv("NEW_TESTING_ENABLED")) && System.getenv("NEW_TESTING_ENABLED").equals("true"));
    // How long a RUNNING test run may go without progress before another module reclaims and restarts it
    public static final int DEFAULT_TRRS_RECLAIM_AFTER_SECONDS = 5 * 60;
    public static final int TRRS_RECLAIM_AFTER_SECONDS = resolveTrrsReclaimAfterSeconds(System.getenv("TRRS_RECLAIM_AFTER_SECONDS"));

    static int resolveTrrsReclaimAfterSeconds(String raw) {
        try {
            int value = Integer.parseInt(raw.trim());
            return value > 0 ? value : DEFAULT_TRRS_RECLAIM_AFTER_SECONDS;
        } catch (Exception e) {
            return DEFAULT_TRRS_RECLAIM_AFTER_SECONDS;
        }
    }
    public static final boolean KAFKA_DEBUG_MODE = (StringUtils.hasLength(System.getenv("KAFKA_DEBUG_MODE")) && System.getenv("KAFKA_DEBUG_MODE").equals("true"));
    // RCA flag: when true, mini-testing skips the insertResultsAndMakeIssues() DB write entirely (result + issue
    // creation are not persisted) so the per-test cost/throughput of everything BUT that I/O can be isolated.
    public static final boolean SKIP_INSERT_TEST_RESULTS = (StringUtils.hasLength(System.getenv("SKIP_INSERT_TEST_RESULTS")) && System.getenv("SKIP_INSERT_TEST_RESULTS").equals("true"));
    public static final int MAX_REQUEST_TIMEOUT = StringUtils.hasLength(System.getenv("MAX_REQUEST_TIMEOUT")) ? Integer.parseInt(System.getenv("MAX_REQUEST_TIMEOUT")) : 15000;
    // Read/call timeout (seconds) used only when replaying the target application request in agentic testing
    // (utility-server ExecuteApiHandler). Scoped so slow chat/tool endpoints don't force a longer timeout on
    // Akto's own control-plane calls, which keep the default 60s.
    public static final int TESTING_TARGET_READ_TIMEOUT_SECONDS = StringUtils.hasLength(System.getenv("AKTO_TESTING_TARGET_READ_TIMEOUT_SECONDS")) ? Integer.parseInt(System.getenv("AKTO_TESTING_TARGET_READ_TIMEOUT_SECONDS")) : 180;
    // Wall-clock cap for a single Kafka test task (agentic runs can span multiple slow target replays).
    public static final int MINI_TESTING_TASK_TIMEOUT_SECONDS = StringUtils.hasLength(System.getenv("MINI_TESTING_TASK_TIMEOUT_SECONDS")) ? Integer.parseInt(System.getenv("MINI_TESTING_TASK_TIMEOUT_SECONDS")) : 300;
    // Wall-clock cap for mini-testing → agent module POST /chat (must cover full orchestration + utility polls).
    public static final int AGENT_CHAT_READ_TIMEOUT_SECONDS = StringUtils.hasLength(System.getenv("AGENT_CHAT_READ_TIMEOUT_SECONDS")) ? Integer.parseInt(System.getenv("AGENT_CHAT_READ_TIMEOUT_SECONDS")) : 600;
    public static final int LINGER_MS_KAFKA = StringUtils.hasLength(System.getenv("LINGER_MS_KAFKA")) ?  Integer.parseInt(System.getenv("LINGER_MS_KAFKA")) : 5000;
    // Must exceed MINI_TESTING_TASK_TIMEOUT_SECONDS or the consumer can be evicted mid-test.
    public static final int MAX_POLL_INTERVAL_MS = StringUtils.hasLength(System.getenv("MAX_POLL_INTERVAL_MS")) ? Integer.parseInt(System.getenv("MAX_POLL_INTERVAL_MS")) : 300000;
    public static final int MAX_WAIT_FOR_SLEEP = StringUtils.hasLength(System.getenv("MAX_WAIT_FOR_SLEEP")) ? Integer.parseInt(System.getenv("MAX_WAIT_FOR_SLEEP")) : 60 ;
    public static final boolean sendLogsForTesting = (StringUtils.hasLength(System.getenv("SEND_LOGS_FOR_TESTING")) && System.getenv("SEND_LOGS_FOR_TESTING").equals("true"));
    public static final String UNDERSCORE = "_";

    public static final String AGENT_BASE_URL = StringUtils.hasLength(System.getenv("AGENT_BASE_URL")) ? System.getenv("AGENT_BASE_URL") : "http://localhost:5500";
    public static final String AUTOMATED_AGENT_BASE_URL = StringUtils.hasLength(System.getenv("AUTOMATED_AGENT_BASE_URL")) ? System.getenv("AUTOMATED_AGENT_BASE_URL") : "http://localhost:8000";

    public static final String AGENT_QUERY_LOGS_SERVICE_URL = StringUtils.hasLength(System.getenv("AGENT_QUERY_LOGS_SERVICE_URL")) ? System.getenv("AGENT_QUERY_LOGS_SERVICE_URL") : "https://observer.akto.io";


    public final static String _AKTO = "AKTO";
    public static final String AKTO_MCP_SERVER_TAG = "mcp-server";
    // The actual MCP server host behind a Gateway — distinct from "gateway-name" (the
    // gateway's own host), needed because a Gateway-fronted MCP server node otherwise has
    // no name of its own to fall back on besides the generic bot-name/"Bedrock Agent" default.
    public static final String AKTO_MCP_SERVER_HOST_TAG = "mcp-server-host";
    public static final String AKTO_GEN_AI_TAG = "gen-ai";
    /**
     * Marks a collection whose service was seen CALLING an AI agent / LLM endpoint.
     * The value is the agent host that was called.
     *
     * Deliberately not AI_AGENT_APP_NAME ("ai-agent"): that key carries a collector-supplied
     * app name for the agent itself, which is the opposite side of the call.
     */
    public static final String AKTO_AI_AGENT_CALLER_TAG = "ai-agent-caller";
    public static final String AKTO_BROWSER_LLM_TAG = "browser-llm";
    public static final String AKTO_GUARD_RAIL_TAG = "guard-rail";
    public static final String AKTO_MCP_TOOLS_TAG = "mcp-tool";
    public static final String AKTO_MCP_RESOURCES_TAG = "mcp-resource";
    public static final String AKTO_MCP_PROMPTS_TAG = "mcp-prompt";
    public static final String HOST_HEADER = "Host";
    public static final String X_TRANSPORT_HEADER = "x-transport";
    public static final String STDIO_TRANSPORT = "STDIO";
    public static final String HTTP_TRANSPORT = "HTTP";

    // Protocol types
    public static final String WEBSOCKET_PROTOCOL = "WEBSOCKET";
    public static final String AKTO_RAG_DATABASE_TAG = "rag-database";
    public static final String AKTO_VECTOR_SEARCH_TAG = "vector-search";
    public static final String AKTO_EMBEDDING_TAG = "embedding";
    public static final String AKTO_SIMILARITY_SEARCH_TAG = "similarity-search";
    public static final String AKTO_RAG_COLLECTION_TAG = "rag-collection";

    // AI Agent source type constants
    public static final String AI_AGENT_SOURCE_N8N = "N8N";
    public static final String AI_AGENT_SOURCE_LANGCHAIN = "LANGCHAIN";
    public static final String AI_AGENT_SOURCE_COPILOT_STUDIO = "COPILOT_STUDIO";
    public static final String AI_AGENT_SOURCE_DATABRICS = "DATABRICKS";
    public static final String AI_AGENT_SOURCE_VERTEX = "VERTEX_AI";
    public static final String AI_AGENT_SOURCE_SNOWFLAKE = "SNOWFLAKE";
    public static final String AI_AGENT_SOURCE_ARCADE_DEV = "ARCADE_DEV";
    public static final String AI_AGENT_SOURCE_MICROSOFT_DEFENDER = "DEFENDER";
    public static final String AI_AGENT_SOURCE_AWS_BEDROCK="AWS_BEDROCK";
    public static final String AI_AGENT_SOURCE_AWS_QUICK="AWS_QUICK";
    // AKTO Alibaba Cloud connector (AI Gateway, Model Studio, AgentRun); metadata in responsePayload.alibabaMetadata.
    public static final String AI_AGENT_SOURCE_ALIBABA_CLOUD="ALIBABA_CLOUD";
    // AKTO Microsoft Foundry connector (foundry-shield); metadata in responsePayload.foundryMetadata.
    public static final String AI_AGENT_SOURCE_AZURE_FOUNDRY="AZURE_FOUNDRY";
    // AKTO Google Cloud Vertex AI connector (vertex-shield); metadata in responsePayload.vertexMetadata.
    // Distinct from AI_AGENT_SOURCE_VERTEX ("VERTEX_AI"), the older source tag.
    public static final String AI_AGENT_SOURCE_GCP_VERTEX_AI="GCP_VERTEX_AI";
    public static final String AI_AGENT_SOURCE_ENDPOINT = "ENDPOINT";
    public static final String AI_AGENT_TAG_BOT_NAME = "bot-name";
    public static final String AI_AGENT_TAG_BOT_SCHEMA_NAME = "bot-schemaname";
    public static final String AI_AGENT_TAG_GATEWAY_NAME = "gateway-name";
    // No literal "gateway-role" tag is ever sent — AWS breaks it into "gateway-role-*"
    // sub-fields (services, actions, resources, etc). Of those, "-resources" is the one
    // that actually identifies what the gateway's role can act on.
    public static final String AI_AGENT_TAG_GATEWAY_ROLE = "gateway-role-resources";
    /**
     * The calling agent behind a gateway request, resolved from the request principal.
     * A gateway fronts many agents, so this — not "gateway-name" — is what tells them
     * apart, and it is the only source for the AI Agent node when an MCP target has
     * already claimed "bot-name".
     */
    public static final String AI_AGENT_TAG_AGENT_NAME = "agent-name";
    /** The gateway's own execution role, as an ARN; the role name is its last path segment. */
    public static final String AI_AGENT_TAG_GATEWAY_EXECUTION_ROLE_ARN = "gateway-execution-role-arn";
    // The gateway's policy names. Inline first: an AgentCore gateway service role typically
    // carries no attached managed policies and keeps every grant inline, so the attached
    // list is empty exactly when the inline one is worth showing.
    public static final String AI_AGENT_TAG_GATEWAY_INLINE_POLICIES = "gateway-role-inline-policies";
    public static final String AI_AGENT_TAG_GATEWAY_POLICIES = "gateway-role-policies";
    /**
     * Caller-supplied requestMetadata, forwarded by the Bedrock log processor under a fixed
     * prefix so an application's own keys can never collide with a tag the pipeline sets.
     * agent_name is the agent that made this particular call; orchestrator_name is the
     * top-level agent that owns the conversation (often, but not always, the same one).
     */
    public static final String AI_AGENT_TAG_REQUEST_METADATA_AGENT_NAME = "request-metadata-agent_name";
    public static final String AI_AGENT_TAG_REQUEST_METADATA_ORCHESTRATOR_NAME = "request-metadata-orchestrator_name";
    /**
     * The conversation identifier, as delivered by a log-processing pipeline that has no
     * request of its own to attach headers to. Already normalised by the producer from
     * whichever spelling the caller used (session_id, sessionId, conversationId, ...), so
     * prefer it over any single raw spelling.
     */
    public static final String AI_AGENT_TAG_SESSION_ID = "session-id";
    /** The Bedrock model id the log processor puts on every record, as a tag and as a header. */
    public static final String AI_AGENT_TAG_MODEL = "model";
    public static final String AI_AGENT_HEADER_BEDROCK_MODEL_ID = "x-bedrock-model-id";
    /**
     * The header every installed agentic source sets to carry a session, and the only one
     * AgentQueryRecord reads. Sources that deliver the session as a tag have it injected
     * under this name so the Traces UI groups their traffic like everyone else's.
     */
    public static final String AI_AGENT_HEADER_INSTALLER_SESSION_ID = "x-akto-installer-akto_session_id";
    /**
     * The per-turn identifier, read by AgentQueryRecord as traceId. It is what folds the spans
     * of one exchange into a single trace, and what every per-trace lookup is keyed on, so a
     * record without it cannot be expanded or re-fetched.
     */
    public static final String AI_AGENT_HEADER_INSTALLER_MESSAGE_ID = "x-akto-installer-akto_message_id";
    /**
     * Bedrock's own per-invocation id, which the log processor already puts on every record.
     * Lower case because header names are normalised on ingest (OriginalHttpRequest.buildHeadersMap).
     */
    public static final String AI_AGENT_HEADER_BEDROCK_REQUEST_ID = "x-request-id";
    /**
     * What the Bedrock log processor sends as the record's ip when it cannot resolve a caller
     * from the identity ARN (identityActor.js). Treated as "no actor" rather than an address.
     */
    public static final String AI_AGENT_UNRESOLVED_ACTOR_IP = "0.0.0.0";
    public static final String AI_AGENT_TAG_SOURCE = "source";
    // Inventory-only record (no conversation): connectors tag it so it draws graph edges but is not a trace.
    public static final String AI_AGENT_TAG_DISCOVERY_TYPE = "discovery-type";
    public static final String AI_AGENT_DISCOVERY_METADATA_ONLY = "METADATA_ONLY";
    // MCP exchange a connector synthesizes for an agent's tools ("tools-list", "tool-call"): it makes endpoints, not a trace.
    public static final String AI_AGENT_TAG_MESSAGE_KIND = "message-kind";
    public static final String AI_AGENT_TAG_CONNECTOR = "connector";
    public static final String AI_AGENT_CONNECTOR_MICROSOFT_DEFENDER = "MICROSOFT_DEFENDER";
    public static final String AI_AGENT_CONNECTOR_SENTINEL = "SENTINELONE";
    public static final String AI_AGENT_CONNECTOR_CROWDSTRIKE = "CROWDSTRIKE";
    public static final String AI_AGENT_APP_NAME = "ai-agent";
    public static final String COPILOT_STUDIO_AI_AGENT_NAME = "copilot-studio";
    public static final String SAAS_AGENT_TAG_NAME = "saas-agent";


    public static final String AKTO_ENDPOINT_SOURCE_TAG = "source";
    public static final String AKTO_ENDPOINT_SOURCE_VALUE = "ENDPOINT";
    public static final String AKTO_COPILOT_SOURCE_VALUE = "COPILOT_STUDIO";
    public static final String AKTO_COPILOT_BOT_NAME_TAG = "bot-name";
    public static final String AKTO_COPILOT_BOT_SCHEMA_TAG = "bot-schemaname";
    public static final String AKTO_COPILOT_BOT_ENVIRONMENT_TAG = "bot-environment-id";
    public static final String AKTO_COPILOT_CONVERSATION_URL_PREFIX = "/copilot/conversation";
    public static final String AKTO_COPILOT_INVENTORY_TAG = "copilot-inventory";

    public static final String STATUS_PENDING = "Pending";
    public static final String STATUS_IN_PROGRESS = "In Progress";
    public static final String STATUS_COMPLETED = "Completed";
    public static final String STATUS_FAILED = "Failed";
}