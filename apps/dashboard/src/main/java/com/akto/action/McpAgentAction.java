package com.akto.action;

import com.akto.dao.ApiCollectionsDao;
import com.akto.dto.ApiCollection;
import com.akto.dto.rbac.UsersCollectionsList;
import com.akto.action.settings.ModuleInfoAction;
import com.akto.service.scripts.validation.ScriptValidationFeedback;
import com.akto.service.scripts.validation.TestScriptValidationContextBuilder;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.akto.agent.AgentClient;
import com.akto.dao.SampleDataDao;
import com.akto.dao.context.Context;
import com.akto.dao.testing.AgentConversationDao;
import com.akto.dto.testing.GenericAgentConversation;
import com.akto.dto.testing.GenericAgentConversation.ConversationType;
import com.akto.dao.UsersDao;
import com.akto.dto.User;
import com.akto.util.Constants;
import com.akto.util.McpTokenGenerator;
import com.mongodb.BasicDBObject;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.BsonField;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;
import org.bson.conversions.Bson;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

public class McpAgentAction extends UserAction {

    private static final Logger logger = LoggerFactory.getLogger(McpAgentAction.class);
    /** Guardrail: very large context breaks MCP /chat or gateway limits and yields 422 (ERROR). */
    private static final int MAX_TEST_RESULT_CONTEXT_CHARS = 120_000;
    static final String TEST_SCRIPT_COLLECTION = "test_script_collection";
    static final String TEST_SCRIPT_VALIDATION = "test_script_validation";
    // Earlier turns sent with a follow-up so the agent can rebuild the chat if it lost its saved history
    private static final int HISTORY_TURNS_FOR_AGENT = 5;
    private static final int HISTORY_TEXT_MAX_CHARS = 4000;
    private String message;
    private String conversationId;
    private BasicDBObject response;
    private String mcpToken;
    private String agentEndpoint;
    private int limit;
    private int skip;
    private String conversationType;
    private String searchQuery;
    private boolean includeMessages = true;
    // Optional user filter, and whether to also return the users that have conversations (to fill the filter)
    private List<Integer> userIds;
    private boolean includeUsers;

    private Map<String, Object> metaData;

    public String chatAndStoreConversation() {
        try {

            String userId = getSUser().getLogin();
            if (userId != null && userId.startsWith("akash+") && userId.endsWith("@akto.io")) {
                addActionError("You are not allowed to use this feature");
                return ERROR.toUpperCase();
            }

            // check for conversation type
            if(conversationType == null) {
                addActionError("Conversation type is required");
                return ERROR.toUpperCase();
            }
            ConversationType conversationTypeEnum = null;
            try {
                conversationTypeEnum = ConversationType.valueOf(this.conversationType);
            } catch (Exception e) {
                addActionError("Invalid conversation type: " + this.conversationType);
                return ERROR.toUpperCase();
            }
            int timeNow = Context.now();

            String accessTokenForRequest = McpTokenGenerator.generateToken(getSUser().getLogin());

            boolean isFirstRequest = true;
            String storedTitle = null;
            if(StringUtils.isNotEmpty(conversationId)) {
                GenericAgentConversation conversation = AgentConversationDao.instance.findOne(Filters.eq("conversationId", conversationId));
                if(conversation != null) {
                    isFirstRequest = false;
                    storedTitle = conversation.getTitle();
                }
            }

            if(isFirstRequest) {
                this.conversationId = UUID.randomUUID().toString();
            }
            AgentClient agentClient = new AgentClient(Constants.AKTO_MCP_SERVER_URL);
            String contextString = "";
            int tokensLimit = 20000;

            if(metaData != null) {
                String type = (String) metaData.get("type");
                Object data = metaData.get("data");
                switch (StringUtils.defaultString(type)) {
                case "sample_request": {
                    // get sample data from metaData
                    // it will be data -> apiCollectionId, url, method
                    if(data != null && data instanceof Map) {
                        Map<String, Object> dataMap = (Map<String, Object>) data;
                        Integer apiCollectionId = (Integer) dataMap.get("apiCollectionId");
                        String url = (String) dataMap.get("url");
                        String method = (String) dataMap.get("method");
                        String latestSampleData = SampleDataDao.getLatestSampleData(apiCollectionId, url, method);
                        if(StringUtils.isNotEmpty(latestSampleData)) {
                            contextString = "Current context: " + latestSampleData;
                        }
                    }
                    break;
                }
                case "dashboard_collections": {
                    // Dashboard collections data sent from UI
                    if(data != null && data instanceof List) {
                        List<Map<String, Object>> collections = (List<Map<String, Object>>) data;
                        contextString = "Dashboard API Collections Data:\n" +
                            "Total collections analyzed: " + collections.size() + "\n" +
                            "Collections with their metrics (endpoints count and risk scores):\n" +
                            collections.toString();
                        // Increase timeout for large data
                        tokensLimit = 60000; // 60 seconds
                    }
                    break;
                }
                case "test_execution_result": {
                    if(data != null && data instanceof Map) {
                        Map<String, Object> dataMap = (Map<String, Object>) data;
                        StringBuilder sb = new StringBuilder("Test Execution Result Context:\n");
                        sb.append("Test Name: ").append(dataMap.getOrDefault("testName", "")).append("\n");
                        sb.append("Test Category: ").append(dataMap.getOrDefault("testCategory", "")).append("\n");
                        sb.append("Vulnerable: ").append(dataMap.getOrDefault("vulnerable", false)).append("\n");
                        sb.append("Severity: ").append(dataMap.getOrDefault("severity", "")).append("\n");
                        sb.append("URL: ").append(dataMap.getOrDefault("url", "")).append("\n");
                        Object originalMsg = dataMap.get("originalMessage");
                        if(originalMsg != null) {
                            sb.append("Original API Request+Response: ").append(originalMsg).append("\n");
                        }
                        Object attemptMsg = dataMap.get("attemptMessage");
                        if(attemptMsg != null) {
                            sb.append("Test Attempt Request+Response: ").append(attemptMsg).append("\n");
                        }
                        Object agenticCtx = dataMap.get("agenticConversationContext");
                        if(agenticCtx != null) {
                            String agenticStr = agenticCtx instanceof String ? (String) agenticCtx : String.valueOf(agenticCtx);
                            if(StringUtils.isNotEmpty(agenticStr)) {
                                sb.append("Agent / LLM Test Conversation:\n").append(agenticStr).append("\n");
                            }
                        }
                        contextString = sb.toString();
                        if(contextString.length() > MAX_TEST_RESULT_CONTEXT_CHARS) {
                            contextString = contextString.substring(0, MAX_TEST_RESULT_CONTEXT_CHARS)
                                + "\n\n[... truncated server-side ...]";
                        }
                        tokensLimit = 40000;
                    }
                    break;
                }
                case "agentic_observe": {
                    // Pass only the minimal asset/device identity (assetName/assetType/collectionIds
                    // or deviceId). The MCP agent fetches what it needs on demand via the focused
                    // akto_agentic_* tools (collections_search / users_search / skills / audit_data)
                    // — see the agentic_observe system prompt in test-editor-services.
                    if (data != null && data instanceof Map) {
                        Map<String, Object> dataMap = (Map<String, Object>) data;
                        String personContext = atlasPersonContext(getSUser(), dataMap);
                        contextString = personContext != null ? personContext : agenticObserveContext(dataMap);
                        tokensLimit = 20000;
                    }
                    break;
                }
                case TEST_SCRIPT_COLLECTION: {
                    // Collection picked in the Ask Akto script-writing mode; access is checked here, not trusted from the client.
                    Integer apiCollectionId = data instanceof Map ? asInteger(((Map<String, Object>) data).get("apiCollectionId")) : null;
                    if (apiCollectionId == null) {
                        addActionError("apiCollectionId is required");
                        return ERROR.toUpperCase();
                    }
                    List<Integer> allowed = UsersCollectionsList.getCollectionsIdForUser(getSUser().getId(), Context.accountId.get());
                    ApiCollection collection = ApiCollectionsDao.instance.getMeta(apiCollectionId);
                    if (collection == null || (allowed != null && !allowed.contains(apiCollectionId))) {
                        addActionError("Collection not found");
                        return ERROR.toUpperCase();
                    }
                    String name = collection.getDisplayName() != null ? collection.getDisplayName() : collection.getName();
                    contextString = "The user picked this collection for the script: '" + name + "' (apiCollectionId "
                        + apiCollectionId + "). Use this id with the collection tools.";
                    break;
                }
                case TEST_SCRIPT_VALIDATION: {
                    // "Ask Akto to fix": the user's own validation outcome, capped, redacted and fenced by the builder.
                    if (!(data instanceof Map)) {
                        addActionError("Validation result is required");
                        return ERROR.toUpperCase();
                    }
                    ScriptValidationFeedback feedback = new ObjectMapper()
                        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                        .convertValue(data, ScriptValidationFeedback.class);
                    contextString = TestScriptValidationContextBuilder.build(feedback);
                    tokensLimit = 60000;
                    break;
                }
                case "insight_result": {
                    // Insights detail view's Ask Akto chat. The frontend sends the exact
                    // InsightResult fields it's already rendering on screen (not just an id to
                    // re-fetch) so the AI is grounded in precisely what the user is looking at,
                    // never a possibly-drifted server-side recompute.
                    if (data != null && data instanceof Map) {
                        Map<String, Object> dataMap = (Map<String, Object>) data;
                        StringBuilder sb = new StringBuilder("Insight Context:\n");
                        appendIfPresent(sb, "Insight", dataMap.get("title"));
                        appendIfPresent(sb, "Status", dataMap.get("status"));
                        appendIfPresent(sb, "Severity", dataMap.get("severity"));
                        appendIfPresent(sb, "Headline", dataMap.get("headline"));

                        Object metricsObj = dataMap.get("metrics");
                        if (metricsObj instanceof List && !((List<?>) metricsObj).isEmpty()) {
                            sb.append("Metrics:\n");
                            for (Object m : (List<?>) metricsObj) {
                                if (m instanceof Map) {
                                    Map<?, ?> metric = (Map<?, ?>) m;
                                    sb.append("- ").append(metric.get("label")).append(": ").append(metric.get("formatted")).append("\n");
                                }
                            }
                        }

                        appendIfPresent(sb, "Concern", dataMap.get("concern"));
                        appendIfPresent(sb, "Impact", dataMap.get("impact"));
                        appendIfPresent(sb, "Remediation", dataMap.get("remediation"));
                        appendIfPresent(sb, "AI Summary", dataMap.get("markdown"));

                        Object evidenceObj = dataMap.get("evidence");
                        if (evidenceObj instanceof List && !((List<?>) evidenceObj).isEmpty()) {
                            sb.append("Evidence:\n");
                            for (Object e : (List<?>) evidenceObj) {
                                if (!(e instanceof Map)) continue;
                                Map<?, ?> table = (Map<?, ?>) e;
                                Object rowsObj = table.get("rows");
                                int rowCount = rowsObj instanceof List ? ((List<?>) rowsObj).size() : 0;
                                sb.append(table.get("title")).append(" (").append(rowCount).append(" of ")
                                        .append(table.get("totalRowCount")).append(" shown):\n");
                                if (rowsObj instanceof List) {
                                    for (Object row : (List<?>) rowsObj) {
                                        sb.append("  ").append(row).append("\n");
                                    }
                                }
                            }
                        }

                        Object caveatsObj = dataMap.get("caveats");
                        if (caveatsObj instanceof List && !((List<?>) caveatsObj).isEmpty()) {
                            sb.append("Caveats:\n");
                            for (Object c : (List<?>) caveatsObj) sb.append("- ").append(c).append("\n");
                        }

                        Object dataGapsObj = dataMap.get("dataGaps");
                        if (dataGapsObj instanceof List && !((List<?>) dataGapsObj).isEmpty()) {
                            sb.append("Data gaps:\n");
                            for (Object g : (List<?>) dataGapsObj) {
                                if (g instanceof Map) {
                                    Map<?, ?> gap = (Map<?, ?>) g;
                                    sb.append("- ").append(gap.get("source")).append("/").append(gap.get("reason"))
                                            .append(": ").append(gap.get("impact")).append("\n");
                                }
                            }
                        }

                        contextString = sb.toString();
                        if (contextString.length() > MAX_TEST_RESULT_CONTEXT_CHARS) {
                            contextString = contextString.substring(0, MAX_TEST_RESULT_CONTEXT_CHARS)
                                + "\n\n[... truncated server-side ...]";
                        }
                        tokensLimit = 40000;
                    }
                    break;
                }
                default:
                    break;
                }
            }

            List<Map<String, String>> history = isFirstRequest ? null : recentTurns(conversationId);

            String userEmail = getSUser() != null ? getSUser().getLogin() : null;
            String contextSource = Context.contextSource.get() != null ? Context.contextSource.get().toString() : null;
            GenericAgentConversation responseFromMcpServer = agentClient.getResponseFromMcpServer(message, conversationId, tokensLimit, storedTitle, conversationTypeEnum, accessTokenForRequest, contextString, userEmail, contextSource, history);
            if(responseFromMcpServer != null) {
                responseFromMcpServer.setCreatedAt(timeNow);
                responseFromMcpServer.setUserId(getSUser().getId());
                // Later turns reuse the first turn's title, so never store the agent's placeholder title
                if (isFirstRequest && isPlaceholderTitle(responseFromMcpServer.getTitle())) {
                    responseFromMcpServer.setTitle(titleFromPrompt(message));
                }
                AgentConversationDao.instance.insertOne(responseFromMcpServer);
            }
            this.response = new BasicDBObject();
            this.response.put("response", responseFromMcpServer.getResponse());
            this.response.put("conversationId", responseFromMcpServer.getConversationId());
            this.response.put("finalSentPrompt", responseFromMcpServer.getFinalSentPrompt());
            this.response.put("tokensUsed", responseFromMcpServer.getTokensUsed());
            this.response.put("title", responseFromMcpServer.getTitle());
        }catch(Exception e) {
            logger.error("Error chatting and storing conversation", e);
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
    }

    /**
     * The last few prompt/response pairs of a conversation, oldest first. The agent keeps its own history in a
     * local file and only uses these when that file is gone (restart, redeploy, another replica).
     */
    private static List<Map<String, String>> recentTurns(String conversationId) {
        List<GenericAgentConversation> turns = AgentConversationDao.instance.getMCollection()
            .find(Filters.eq(GenericAgentConversation._CONVERSATION_ID, conversationId))
            .projection(Projections.include("prompt", "response"))
            .sort(Sorts.descending("createdAt"))
            .limit(HISTORY_TURNS_FOR_AGENT)
            .into(new ArrayList<>());
        Collections.reverse(turns);

        List<Map<String, String>> history = new ArrayList<>();
        for (GenericAgentConversation turn : turns) {
            if (StringUtils.isBlank(turn.getPrompt()) || StringUtils.isBlank(turn.getResponse())) {
                continue;
            }
            Map<String, String> pair = new HashMap<>();
            pair.put("prompt", StringUtils.abbreviate(turn.getPrompt(), HISTORY_TEXT_MAX_CHARS));
            pair.put("response", StringUtils.abbreviate(turn.getResponse(), HISTORY_TEXT_MAX_CHARS));
            history.add(pair);
        }
        return history;
    }

    public String fetchHistory() {
        try {
            int fetchLimit = limit > 0 ? limit : 5;
            boolean singleConversation = StringUtils.isNotEmpty(conversationId);

            List<Bson> matchFilters = new ArrayList<>();
            matchFilters.add(AgentConversationDao.instance.getContextSourceFilter());
            if (singleConversation) {
                matchFilters.add(Filters.eq(GenericAgentConversation._CONVERSATION_ID, conversationId));
            } else if (StringUtils.isNotEmpty(searchQuery)) {
                matchFilters.add(Filters.regex("title", Pattern.compile(Pattern.quote(searchQuery), Pattern.CASE_INSENSITIVE)));
            }
            if (!singleConversation && userIds != null && !userIds.isEmpty()) {
                matchFilters.add(Filters.in(GenericAgentConversation.USER_ID, userIds));
            }

            List<Bson> pipeline = new ArrayList<>();

            pipeline.add(Aggregates.match(Filters.and(matchFilters)));
            // One document per turn: oldest first for a single conversation (chat order), newest first for the list
            pipeline.add(Aggregates.sort(singleConversation
                ? Sorts.ascending("createdAt", "lastUpdatedAt")
                : Sorts.descending("lastUpdatedAt")));
            BasicDBObject groupedId = new BasicDBObject("_id", "$conversationId");
            List<BsonField> groupAccumulators = new ArrayList<>();
            groupAccumulators.add(Accumulators.max("lastUpdatedAt", "$lastUpdatedAt"));
            groupAccumulators.add(singleConversation
                ? Accumulators.first("title", "$title")
                : Accumulators.last("title", "$title"));
            groupAccumulators.add(Accumulators.sum("tokensUsed", "$tokensUsed"));
            groupAccumulators.add(Accumulators.sum("turns", 1));
            // Stored titles are cut to ~50 chars; the list is sorted newest-first, so last() is the opening prompt
            groupAccumulators.add(singleConversation
                ? Accumulators.first("firstPrompt", "$prompt")
                : Accumulators.last("firstPrompt", "$prompt"));
            // $max skips documents without the field, so conversations stored before userId existed still resolve
            groupAccumulators.add(Accumulators.max("userId", "$" + GenericAgentConversation.USER_ID));
            groupAccumulators.add(Accumulators.first("conversationType", "$conversationType"));
            if (singleConversation || includeMessages) {
                groupAccumulators.add(Accumulators.push("messages", new BasicDBObject()
                    .append("prompt", "$prompt")
                    .append("response", "$response")
                    .append("createdAt", "$createdAt")
                ));
            }

            pipeline.add(Aggregates.group(groupedId, groupAccumulators.toArray(new BsonField[0])));
            // $group doesn't preserve order, so re-sort before limiting to keep the latest conversations
            pipeline.add(Aggregates.sort(Sorts.descending("lastUpdatedAt")));
            if (!singleConversation) {
                if (skip > 0) {
                    pipeline.add(Aggregates.skip(skip));
                }
                pipeline.add(Aggregates.limit(fetchLimit));
            }
            MongoCursor<BasicDBObject> cursor = AgentConversationDao.instance.getMCollection()
                .aggregate(pipeline, BasicDBObject.class)
                .cursor();
            
            List<BasicDBObject> conversations = new ArrayList<>();
            while (cursor.hasNext()) {
                BasicDBObject doc = cursor.next();
                conversations.add(doc);
            }

            attachUserEmails(conversations);

            BasicDBObject result = new BasicDBObject();
            result.put("history", conversations);
            if (!singleConversation) {
                // A non-empty page shorter than the limit is the last one, so the total is known without another query
                boolean lastPage = !conversations.isEmpty() && conversations.size() < fetchLimit;
                result.put("total", lastPage
                    ? skip + conversations.size()
                    : countConversations(Filters.and(matchFilters)));
            }
            if (includeUsers) {
                result.put("users", fetchConversationUsers());
            }
            this.response = result;

            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            logger.error("Error fetching conversation history", e);
            addActionError("Failed to fetch history: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    /** Replaces each row's stored user id with that user's login (as userEmail). */
    private static void attachUserEmails(List<BasicDBObject> conversations) {
        Set<Integer> userIds = new HashSet<>();
        for (BasicDBObject conversation : conversations) {
            Object id = conversation.get("userId");
            if (id instanceof Number) {
                userIds.add(((Number) id).intValue());
            }
        }
        Map<Integer, String> loginById = loginsById(userIds);
        for (BasicDBObject conversation : conversations) {
            Object id = conversation.remove("userId");
            String login = id instanceof Number ? loginById.get(((Number) id).intValue()) : null;
            if (login != null) {
                conversation.put("userEmail", login);
            }
        }
    }

    /** Users who have conversations in the current context, as {id, email}, for the user filter. */
    private static List<BasicDBObject> fetchConversationUsers() {
        Set<Integer> ids = AgentConversationDao.instance.getMCollection()
            .distinct(GenericAgentConversation.USER_ID, AgentConversationDao.instance.getContextSourceFilter(), Integer.class)
            .into(new HashSet<>());
        List<BasicDBObject> users = new ArrayList<>();
        loginsById(ids).forEach((id, login) -> users.add(new BasicDBObject("id", id).append("email", login)));
        users.sort(Comparator.comparing(user -> user.getString("email")));
        return users;
    }

    private static Map<Integer, String> loginsById(Set<Integer> userIds) {
        Map<Integer, String> loginById = new HashMap<>();
        if (!userIds.isEmpty()) {
            for (User user : UsersDao.instance.findAll(Filters.in(User.ID, userIds), Projections.include(User.LOGIN))) {
                loginById.put(user.getId(), user.getLogin());
            }
        }
        return loginById;
    }

    /** Number of matching conversations (not turns). */
    private static int countConversations(Bson matchFilter) {
        BasicDBObject countDoc = AgentConversationDao.instance.getMCollection()
            .aggregate(Arrays.asList(
                Aggregates.match(matchFilter),
                Aggregates.group("$conversationId"),
                Aggregates.count("total")), BasicDBObject.class)
            .first();
        return countDoc != null ? countDoc.getInt("total") : 0;
    }

    public String deleteConversationHistory() {
        if(conversationId == null || conversationId.isEmpty()) {
            addActionError("Conversation ID is required");
            return ERROR.toUpperCase();
        }
        try {
            AgentConversationDao.instance.deleteAll(Filters.eq("conversationId", conversationId));
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            logger.error("Error deleting conversation history", e);            addActionError("Failed to delete conversation history: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    // Same value as ARGUS_CHAT_SCOPE in the Agent discovery page.
    static final String SCOPE_AGENT_DISCOVERY = "argus_agent_discovery";

    // An asset or device goes in as identity only, and the agent fetches the rest with its tools. The discovery
    // overview goes in whole instead: the user is looking at it, so the answer has to match it.
    static String agenticObserveContext(Map<String, Object> dataMap) {
        String scope = (String) dataMap.getOrDefault("scope", "");
        boolean overview = SCOPE_AGENT_DISCOVERY.equals(scope);
        String scopeLabel = overview ? "Agent discovery overview" : "device".equals(scope) ? "Single device" : "asset".equals(scope) ? "Single agentic asset" : "Agentic context";
        String guidance = overview
            ? "This is the Agent discovery page the user is looking at: counts, findings and the ranked to-do list. "
                + "Answer from it, and use the akto_agentic_* tools (with the asset ids in it) for anything it does not show."
            : "This is only the asset/device identity — use the akto_agentic_* tools "
                + "(with the collectionIds, assetName, or deviceId below) to fetch its data before answering.";
        try {
            return "CONTEXT SCOPE: " + scopeLabel + ". " + guidance + "\n\n" + new ObjectMapper().writeValueAsString(dataMap);
        } catch (Exception e) {
            return "Agentic Observe Context: " + dataMap.toString();
        }
    }

    static final String SCOPE_ATLAS_PEOPLE = "atlas_devices_employees";
    private static final List<String> PERSON_CONTEXT_OMITTED_KEYS = Arrays.asList("violationHosts", "moduleId", "key");

    static String atlasPersonContext(User user, Map<String, Object> dataMap) {
        if (!SCOPE_ATLAS_PEOPLE.equals(dataMap.get("scope"))) return null;
        Object kind = dataMap.get("atlasKind");
        Object id = dataMap.get("atlasId");
        Object scope = dataMap.get("deviceScope");
        if (!(kind instanceof String) || !(id instanceof String) || StringUtils.isBlank((String) id)) return null;
        Map<String, Object> detail = new ModuleInfoAction().atlasPersonDetailForChat(user, (String) kind, (String) id, scope instanceof String ? (String) scope : null);
        if (detail == null) return null;
        return atlasPersonPrompt((String) kind, (String) id, detail);
    }

    static String atlasPersonPrompt(String kind, String id, Map<String, Object> detail) {
        String subject = "device".equals(kind) ? "device" : "employee";
        Map<String, Object> shown = withoutOmittedKeys(detail);
        String window = utcDate(detail.get("violationStartTimestamp")) + " to " + utcDate(detail.get("violationEndTimestamp")) + " (UTC)";
        String header = "CONTEXT SCOPE: Atlas Devices & employees panel for the " + subject + " \"" + id + "\". "
            + "The JSON below is exactly what the panel shows the user, so it is already resolved: never say this " + subject
            + " cannot be found, and never look it up with akto_agentic_users_search. Answer from it first; its counts are the ones the user sees. "
            + "Violation counts cover " + window + ". "
            + "For anything it does not include (activity, traffic, individual violations, skill content, comparisons with others), "
            + "call the akto_agentic_* tools scoped with the collectionId values of its tools as collectionIds. "
            + "Each tool's approved/personal/misconfigured flags and the unapprovedTools count say which tools need a decision.";
        try {
            String json = new ObjectMapper().writeValueAsString(shown);
            if (json.length() > MAX_TEST_RESULT_CONTEXT_CHARS) {
                json = json.substring(0, MAX_TEST_RESULT_CONTEXT_CHARS) + "\n[... truncated server-side ...]";
            }
            return header + "\n\n" + json;
        } catch (Exception e) {
            return header + "\n\n" + shown;
        }
    }

    private static Map<String, Object> withoutOmittedKeys(Map<String, Object> source) {
        Map<String, Object> copy = new HashMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            if (PERSON_CONTEXT_OMITTED_KEYS.contains(entry.getKey())) continue;
            Object value = entry.getValue();
            if (value instanceof List) {
                List<Object> items = new ArrayList<>();
                for (Object item : (List<?>) value) items.add(item instanceof Map ? withoutOmittedKeys((Map<String, Object>) item) : item);
                value = items;
            }
            copy.put(entry.getKey(), value);
        }
        return copy;
    }

    private static String utcDate(Object epochSeconds) {
        if (!(epochSeconds instanceof Number) || ((Number) epochSeconds).longValue() <= 0) return "unknown";
        return Instant.ofEpochSecond(((Number) epochSeconds).longValue()).toString();
    }

    private static void appendIfPresent(StringBuilder sb, String label, Object value) {
        if (value == null) {
            return;
        }
        String text = value instanceof String ? (String) value : String.valueOf(value);
        if (StringUtils.isNotEmpty(text)) {
            sb.append(label).append(": ").append(text).append("\n");
        }
    }

    private static final int MAX_TITLE_LENGTH = 60;

    // Blank, "Untitled", or the "null" text AgentClient produces for a JSON null title
    private static boolean isPlaceholderTitle(String title) {
        return StringUtils.isBlank(title) || "Untitled".equalsIgnoreCase(title.trim())
            || "null".equalsIgnoreCase(title.trim());
    }

    private static String titleFromPrompt(String prompt) {
        String title = prompt == null ? "" : prompt.replaceAll("\\s+", " ").trim();
        if (title.isEmpty()) {
            return "Untitled";
        }
        return title.length() > MAX_TITLE_LENGTH ? title.substring(0, MAX_TITLE_LENGTH - 3).trim() + "..." : title;
    }

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
    public String getConversationId() { return conversationId; }
    public void setConversationId(String conversationId) { this.conversationId = conversationId; }
    public BasicDBObject getResponse() { return response; }
    public void setResponse(BasicDBObject response) { this.response = response; }
    public String getMcpToken() { return mcpToken; }
    public void setMcpToken(String mcpToken) { this.mcpToken = mcpToken; }
    public String getAgentEndpoint() { return agentEndpoint; }
    public void setAgentEndpoint(String agentEndpoint) { this.agentEndpoint = agentEndpoint; }
    public int getLimit() { return limit; }
    public void setLimit(int limit) { this.limit = limit; }
    public int getSkip() { return skip; }
    public void setSkip(int skip) { this.skip = skip; }
    public String getConversationType() { return conversationType; }
    public void setConversationType(String conversationType) { this.conversationType = conversationType; }
    public String getSearchQuery() { return searchQuery; }
    public void setSearchQuery(String searchQuery) { this.searchQuery = searchQuery; }
    public List<Integer> getUserIds() { return userIds; }
    public void setUserIds(List<Integer> userIds) { this.userIds = userIds; }
    public boolean isIncludeUsers() { return includeUsers; }
    public void setIncludeUsers(boolean includeUsers) { this.includeUsers = includeUsers; }
    public boolean isIncludeMessages() { return includeMessages; }
    public void setIncludeMessages(boolean includeMessages) { this.includeMessages = includeMessages; }
    public Map<String, Object> getMetaData() { return metaData; }
    public void setMetaData(Map<String, Object> metaData) {
        this.metaData = metaData;
    }


    private static Integer asInteger(Object value) {
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        try {
            return value == null ? null : Integer.valueOf(value.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

}
