package com.akto.dto.monitoring;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public class ModuleInfoConstants {

    public static final String REDACTED_PLACEHOLDER = "********";

    public static final Set<String> SECRET_ENV_KEYS = new HashSet<String>() {{
        add("AKTO_API_TOKEN");
    }};

    // additionalData.envOverrides: the Endpoint Shield values an admin set on the dashboard, kept
    // apart from additionalData.env (which the agent re-seeds with its local values after a
    // reinstall). The agent reads them back at startup (database-abstractor
    // fetchModuleEnvOverrides) so a reinstall keeps the dashboard's settings.
    public static final String ENV_OVERRIDES_KEY = "envOverrides";

    // Never recorded as overrides: the token and connection URLs belong to the install that
    // carries them (restoring an old one would cut a reinstalled device off), and
    // UPDATE_TO_LATEST_VERSION is a one-shot trigger the agent clears after the update.
    public static final Set<String> ENDPOINT_SHIELD_NOT_RESTORED_ENV_KEYS = new HashSet<String>() {{
        add("AKTO_API_TOKEN");
        add("DATABASE_ABSTRACTOR_SERVICE_URL");
        add("AKTO_API_BASE_URL");
        add("UPDATE_TO_LATEST_VERSION");
    }};

    public static boolean isRestorableEndpointShieldEnvKey(String key) {
        Map<String, String> allowed = ALLOWED_ENV_KEYS_BY_MODULE.get(ModuleInfo.ModuleType.MCP_ENDPOINT_SHIELD);
        return key != null
                && allowed != null && allowed.containsKey(key)
                && !SECRET_ENV_KEYS.contains(key)
                && !ENDPOINT_SHIELD_NOT_RESTORED_ENV_KEYS.contains(key);
    }

    // Whitelist of environment variables that are safe to expose/collect
    // This is the single source of truth for allowed environment variables
    // Organized by module type
    public static final Map<ModuleInfo.ModuleType, Map<String, String>> ALLOWED_ENV_KEYS_BY_MODULE = new HashMap<ModuleInfo.ModuleType, Map<String, String>>() {{
        put(ModuleInfo.ModuleType.TRAFFIC_COLLECTOR, new HashMap<String, String>() {{
            put("AKTO_KAFKA_BROKER_MAL", "Kafka Broker MAL");
            put("AKTO_KAFKA_BROKER_URL", "Kafka Broker URL");
            put("AKTO_TRAFFIC_BATCH_SIZE", "Traffic Batch Size");
            put("AKTO_TRAFFIC_BATCH_TIME_SECS", "Traffic Batch Time (Seconds)");
            put("AKTO_LOG_LEVEL", "Log Level");
            put("DEBUG_URLS", "Debug URLs (url1,url2,url3)");
            put("AKTO_K8_METADATA_CAPTURE", "K8 Metadata Capture");
            put("AKTO_THREAT_ENABLED", "Threat Enabled");
            put("AKTO_IGNORE_ENVOY_PROXY_CALLS", "Ignore Envoy Proxy Calls");
            put("AKTO_IGNORE_IP_TRAFFIC", "Ignore IP Traffic");
            put("AKTO_SYSTEM_CPU_SOFT_CORES", "System CPU Soft Cores");
            put("AKTO_SYSTEM_CPU_HARD_CORES", "System CPU Hard Cores");
            put("AKTO_SYSTEM_CPU_SOFT_ADD_CORES", "System CPU Soft Additional Cores over system detected baseline");
            put("AKTO_SYSTEM_CPU_HARD_ADD_CORES", "System CPU Hard Additional Cores over system detected baseline");
            put("AKTO_SYSTEM_CPU_CHECK_INTERVAL_SEC", "System CPU Check Interval (Seconds)");
            put("AKTO_PAUSE_INGESTION", "Pause Ingestion");
        }});
   

        put(ModuleInfo.ModuleType.AKTO_AGENT_GATEWAY, new HashMap<String, String>() {{
            put("AKTO_API_BASE_URL", "URL for Akto data ingestion service");
            put("APP_SERVER_NAME", "Name to identify this agent server for policy filtering, If not set, will be automatically extracted from APP_URL hostname");
            put("SKIP_THREAT", "Set to true to skip sending threat reports to Akto");
            put("REQUEST_TIMEOUT", "Timeout for forwarding requests to AI agent");
            put("ALLOWED_HTTP_METHODS", "Comma-separated list of allowed HTTP methods");
            put("APPLY_GUARDRAILS_TO_SSE", "Apply guardrails to SSE (Server-Sent Events / text/event-stream) requests");
            put("GUARDRAIL_ENDPOINTS", "Specific endpoints to apply guardrails");
            put("GUARDRAIL_FIELD_MAPPING", "Per-endpoint JSON paths for user prompt field. Format: METHOD:PATH:requestPath,responsePath. Multiple paths per side are pipe-separated (first match wins).");
        }});

        put(ModuleInfo.ModuleType.THREAT_DETECTION, new HashMap<String, String>() {{
            put("AKTO_TRAFFIC_KAFKA_BOOTSTRAP_SERVER", "Traffic Kafka Bootstrap Server");
            put("AKTO_INTERNAL_KAFKA_BOOTSTRAP_SERVER", "Internal Kafka Bootstrap Server");
            put("AKTO_THREAT_DETECTION_LOCAL_REDIS_URI", "Local Redis URI");
            put("AGGREGATION_RULES_ENABLED", "Aggregation Rules Enabled");
            put("AKTO_THREAT_PROTECTION_BACKEND_URL", "Threat Protection Backend URL");
            put("AKTO_MONGO_CONN", "MongoDB Connection String");
            put("RUNTIME_MODE", "Runtime Mode");
            put("AKTO_THREAT_PROTECTION_BACKEND_TOKEN", "Threat Protection Backend Token");
            put("DATABASE_ABSTRACTOR_SERVICE_TOKEN", "Database Abstractor Token");
            put("AKTO_LOG_LEVEL", "Log Level");
        }});

        put(ModuleInfo.ModuleType.MINI_RUNTIME, new HashMap<String, String>() {{
            put("DEBUG_URLS", "Debug URLs (url1,url2,url3)");
            put("DEBUG_HOSTS", "Debug Hosts (host1,host2,host3)");
        }});


        put(ModuleInfo.ModuleType.MINI_TESTING, new HashMap<String, String>() {{
            put("DATABASE_ABSTRACTOR_SERVICE_TOKEN", "Database Abstractor Service Token");
            put("AKTO_LOG_LEVEL", "Akto Log Level");
            put("DATABASE_ABSTRACTOR_SERVICE_URL", "Database Abstractor Service URL");
            put("NEW_TESTING_ENABLED", "New Testing Enabled");
            put("KAFKA_BROKER_URL", "Kafka Broker URL");
            put("KAFKA_AUTH_ENABLED", "Kafka Auth Enabled"); 
            put("RUNTIME_MODE", "Runtime Mode");
            put("LINGER_MS_KAFKA", "Kafka Linger MS");
            put("SEND_LOGS_FOR_TESTING", "Send Logs For Testing");
            put("AGENT_BASE_URL", "Agent Base URL");
            put("AUTOMATED_AGENT_BASE_URL", "Automated Agent Base URL");
        }});

        put(ModuleInfo.ModuleType.MCP_ENDPOINT_SHIELD, new java.util.LinkedHashMap<String, String>() {{
            put("AKTO_API_TOKEN", "Akto API Token");
            put("DATABASE_ABSTRACTOR_SERVICE_URL", "Database Abstractor Service URL");
            put("AKTO_API_BASE_URL", "Akto API Base URL");
            put("ENABLE_MCP_WRAP_CLAUDE", "Enable MCP Wrap for Claude");
            put("ENABLE_MCP_WRAP_CURSOR", "Enable MCP Wrap for Cursor");
            put("ENABLE_MCP_WRAP_VSCODE", "Enable MCP Wrap for VS Code");
            put("ENABLE_MCP_WRAP_WINDSURF", "Enable MCP Wrap for Windsurf");
            put("ENABLE_MCP_WRAP_CODEX", "Enable MCP Wrap for Codex");
            put("ENABLE_MCP_WRAP_GITHUB_CLI", "Enable MCP Wrap for GitHub CLI");
            put("ENABLE_MCP_WRAP_ANTIGRAVITY", "Enable MCP Wrap for Antigravity");
            put("ENABLE_MCP_HOOKS_CLAUDE", "MCP Hooks path for Claude");
            put("ENABLE_MCP_HOOKS_CURSOR", "MCP Hooks path for Cursor");
            put("ENABLE_MCP_HOOKS_GEMINI", "MCP Hooks path for Gemini");
            put("ENABLE_MCP_HOOKS_CODEX", "MCP Hooks path for Codex");
            put("ENABLE_MCP_HOOKS_GITHUB_CLI", "MCP Hooks path for GitHub CLI");
            put("ENABLE_MCP_HOOKS_VSCODE_COPILOT", "MCP Hooks path for VS Code Copilot");
            put("ENABLE_MCP_HOOKS_KIRO_CLI", "MCP Hooks path for Kiro CLI");
            put("ENABLE_MCP_HOOKS_OPENCODE", "MCP Hooks path for OpenCode");
            put("ENABLE_MCP_HOOKS_PI", "MCP Hooks path for Pi");
            put("ENABLE_PROMPT_HOOKS_CLAUDE", "Prompt Hooks path for Claude");
            put("ENABLE_PROMPT_HOOKS_CURSOR", "Prompt Hooks path for Cursor");
            put("ENABLE_PROMPT_HOOKS_GEMINI", "Prompt Hooks path for Gemini");
            put("ENABLE_PROMPT_HOOKS_CODEX", "Prompt Hooks path for Codex");
            put("ENABLE_PROMPT_HOOKS_GITHUB_CLI", "Prompt Hooks path for GitHub CLI");
            put("ENABLE_PROMPT_HOOKS_VSCODE_COPILOT", "Prompt Hooks path for VS Code Copilot");
            put("ENABLE_PROMPT_HOOKS_KIRO_CLI", "Prompt Hooks path for Kiro CLI");
            put("ENABLE_PROMPT_HOOKS_OPENCODE", "Prompt Hooks path for OpenCode");
            put("ENABLE_PROMPT_HOOKS_PI", "Prompt Hooks path for Pi");
            put("ENABLE_CLAUDE_SETTINGS_CONFIG_SCAN", "Claude Settings Config");
            put("ENABLE_CLAUDE_DESKTOP_SETTINGS_CONFIG_SCAN", "Claude Desktop Settings Config");
            put("ENABLE_CODEX_SETTINGS_CONFIG_SCAN", "Codex Settings Config");
            put("ENABLE_COPILOT_CLI_SETTINGS_CONFIG_SCAN", "Copilot CLI Settings Config");
            put("ENABLE_SYSTEM_PROXY", "Enable System Proxy");
            put("ENABLE_WSL", "Install inside users' WSL2 distros (Windows)");
            put("ENABLE_AUTO_UPDATE", "Enable Auto Update");
            put("UPDATE_TO_LATEST_VERSION", "Update To Latest Version");
        }});
    }};

    private ModuleInfoConstants() {
        // Private constructor to prevent instantiation
    }
}
