package com.akto.threat.backend.utils;

import com.akto.ProtoMessageUtils;
import com.akto.dto.threat_detection_backend.MaliciousEventDto;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.HostScope;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListMaliciousRequestsResponse;
import com.akto.proto.generated.threat_detection.message.sample_request.v1.Metadata;
import com.akto.threat.backend.constants.MongoDBCollection;
import com.akto.threat.backend.dao.MaliciousEventDao;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.protobuf.TextFormat;
import com.mongodb.client.AggregateIterable;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import org.bson.Document;
import org.bson.conversions.Bson;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class ThreatUtils {

  /*
   * Events of the given hosts, matched the same way as the activity list: exact host, loose "device service"
   * key, or claude-config events by device id. Null when nothing is given.
   */
  public static final long REGEX_MAX_TIME_MS = Long.parseLong(
      System.getenv().getOrDefault("LATEST_API_ORIG_REGEX_MAX_TIME_MS", "120000")
  );

  public static String anchorLookaheadRegex(String regex) {
    if (regex != null && regex.startsWith("(?i)(?=")) {
      return "(?is)^" + regex.substring(4);
    }
    return regex;
  }

  public static Document hostAttributionMatch(List<String> hosts, List<String> looseHostKeys,
                                              List<String> claudeDeviceIds, boolean matchClaudeConfig) {
    // Every branch is a plain condition on `host`, never $expr: a host condition can be answered from
    // an index's keys (host bounds, no document fetch), while a $expr over $split/$concat cannot, which
    // made one device's list/count read every ENDPOINT event document (~20-35s on 115k events).
    List<Document> hostOrConditions = new ArrayList<>();
    if (!hosts.isEmpty()) {
      hostOrConditions.add(new Document("host", new Document("$in", hosts)));
    }
    hostOrConditions.addAll(looseHostKeyConditions(looseHostKeys));
    if (matchClaudeConfig) {
      hostOrConditions.add(new Document("host",
          Pattern.compile("^[^.]+\\.(claude-settings|claude)$", Pattern.CASE_INSENSITIVE)));
    } else {
      hostOrConditions.addAll(claudeConfigDeviceConditions(claudeDeviceIds));
    }
    if (hostOrConditions.isEmpty()) {
      return null;
    }
    return hostOrConditions.size() == 1 ? hostOrConditions.get(0) : new Document("$or", hostOrConditions);
  }

  private static final String REGEX_METACHARACTERS = "\\.[]{}()*+?^$|";

  static String regexEscape(String literal) {
    StringBuilder out = new StringBuilder(literal.length() + 4);
    for (char c : literal.toCharArray()) {
      if (REGEX_METACHARACTERS.indexOf(c) >= 0) {
        out.append('\\');
      }
      out.append(c);
    }
    return out.toString();
  }

  /**
   * A loose key is "<first segment> <last segment>" of a host. One anchored regex per device matches
   * every host whose first segment is that device and whose last segment is one of its services
   * ("dev.svc" or "dev.<anything>.svc"), which is exactly what the key comparison matched. The literal
   * prefix "dev." lets Mongo bound an index scan on host.
   */
  static List<Document> looseHostKeyConditions(List<String> looseHostKeys) {
    Map<String, Set<String>> servicesByDevice = new LinkedHashMap<>();
    for (String key : looseHostKeys) {
      int space = key == null ? -1 : key.indexOf(' ');
      if (space <= 0 || space == key.length() - 1) {
        continue; // not "<device> <service>", so it never matched any host
      }
      servicesByDevice.computeIfAbsent(key.substring(0, space), d -> new LinkedHashSet<>()).add(key.substring(space + 1));
    }
    List<Document> conditions = new ArrayList<>();
    for (Map.Entry<String, Set<String>> entry : servicesByDevice.entrySet()) {
      String services = entry.getValue().stream().map(ThreatUtils::regexEscape).collect(Collectors.joining("|"));
      conditions.add(new Document("host",
          Pattern.compile("^" + regexEscape(entry.getKey()) + "\\.(?:.*\\.)?(?:" + services + ")$")));
    }
    return conditions;
  }

  /**
   * Claude config scanner events ("<device>.claude" / "<device>.claude-settings", the service part in any
   * case) of the given devices. The device part stays case-sensitive, as before.
   */
  static List<Document> claudeConfigDeviceConditions(List<String> claudeDeviceIds) {
    List<Document> conditions = new ArrayList<>();
    for (String deviceId : new LinkedHashSet<>(claudeDeviceIds)) {
      if (deviceId == null || deviceId.isEmpty()) {
        continue;
      }
      conditions.add(new Document("host",
          Pattern.compile("^" + regexEscape(deviceId) + "\\.(?i:claude-settings|claude)$")));
    }
    return conditions;
  }

  /** Match limiting an aggregation to the request's HostScope (some agents only); matches nothing when its lists are all empty. */
  public static Document hostScopeMatch(HostScope scope) {
    Document match = hostAttributionMatch(scope.getHostsList(), scope.getLooseHostKeysList(), scope.getClaudeDeviceIdsList(), false);
    return match != null ? match : new Document("host", new Document("$in", Collections.emptyList()));
  }

  /** Activity detail lookups can match exact names and the list's device patterns in one predicate. */
  public static Document activityDetailHostScope(HostScope scope) {
    List<Object> hosts = new ArrayList<>(scope.getHostsList());
    looseHostKeyConditions(scope.getLooseHostKeysList()).forEach(d -> hosts.add(d.get("host", Pattern.class)));
    claudeConfigDeviceConditions(scope.getClaudeDeviceIdsList()).forEach(d -> hosts.add(d.get("host", Pattern.class)));
    return new Document("host", new Document("$in", hosts));
  }

  /** Adds the host scope to a $match document, alongside any $and it already has. */
  public static void andHostScope(Document match, Document hostScopeMatch) {
    if (hostScopeMatch == null) {
      return;
    }
    List<Object> and = new ArrayList<>();
    Object existing = match.get("$and");
    if (existing instanceof List) {
      and.addAll((List<?>) existing);
    }
    and.add(hostScopeMatch);
    match.put("$and", and);
  }

  /** Adds the host scope as the first stage of an events aggregation (Mongo merges it with the following $match). */
  public static void addHostScope(List<Document> pipeline, Document hostScopeMatch) {
    if (hostScopeMatch != null) {
      pipeline.add(0, new Document("$match", hostScopeMatch));
    }
  }

    private static final boolean USE_ACTOR_INFO_TABLE = Boolean.parseBoolean(
      System.getenv().getOrDefault("USE_ACTOR_INFO_TABLE", "false")
    );

    private static final List<String> ENDPOINT_POLICY_FILTER_IDS = Arrays.asList(
        "MCPGuardrails", "AuditPolicy", "MCPMaliciousComponent"
    );

    public static Document buildSimpleContextFilterNew(String contextSource, String accountId) {
        if (contextSource == null || contextSource.isEmpty()) {
            contextSource = CONTEXT_SOURCE.API.name();
        }

        if (USE_ACTOR_INFO_TABLE && "API".equalsIgnoreCase(contextSource)) {
            return new Document("contextSource", "API");
        }

        Document contextSourceFilter = new Document("contextSource", contextSource);

        // For legacy accounts, include a legacy filter for backward compatibility
        List<Integer> legacyAccounts = Arrays.asList(1700087964, 1726615470, 1728622642, 1737683011, 1745563576, 1760499072);
        try {
            if (accountId != null && legacyAccounts.contains(Integer.parseInt(accountId))) {
                Document legacyFilter = buildLegacyContextFilter(contextSource);
                return new Document("$or", Arrays.asList(contextSourceFilter, legacyFilter));
            }
        } catch (NumberFormatException ignored) {
        }

        return contextSourceFilter;
    }

    public static Document buildSimpleContextFilter(String contextSource, String accountId) {
        return buildSimpleContextFilterNew(contextSource, accountId);
    }

    private static Document buildLegacyContextFilter(String contextSource) {
        Document nullOrNotExistsCondition = new Document("$or", Arrays.asList(
            new Document("contextSource", null),
            new Document("contextSource", new Document("$exists", false))
        ));

        String contextSourceUpper = contextSource.toUpperCase();
        Document filterIdCondition;

        switch (contextSourceUpper) {
            case "AGENTIC":
                filterIdCondition = new Document("filterId", new Document("$in", ENDPOINT_POLICY_FILTER_IDS));
                break;
            case "ENDPOINT":
                filterIdCondition = new Document("filterId", new Document("$in", Collections.emptyList()));
                break;

            default:
                filterIdCondition = new Document("filterId", new Document("$nin", ENDPOINT_POLICY_FILTER_IDS));
                break;
        }

        return new Document("$and", Arrays.asList(nullOrNotExistsCondition, filterIdCondition));
    }

    public static final Pattern SKILLS_ENDPOINT_PATTERN = Pattern.compile("^/skills/");
    public static final int SKILLS_ENDPOINT_PREFIX_LENGTH = "/skills/".length();

    // Excludes /skills/<name> endpoint events (skill invocations) from dashboard-level violation
    // aggregations - same partition MaliciousEventService.listMaliciousRequests already applies
    // for the Active tab via skillEvalMode="exclude". ENDPOINT (Atlas) only, matching that
    // existing convention; a no-op Document for other contexts.
    public static Document excludeSkillEndpointFilter(String contextSource) {
        if (!"ENDPOINT".equalsIgnoreCase(contextSource)) {
            return new Document();
        }
        if (USE_EVAL_TYPE_READS) {
            return new Document(MaliciousEventDto.EVAL_TYPE, new Document("$ne", MaliciousEventDto.EVAL_TYPE_SKILL));
        }
        return new Document("latestApiEndpoint", new Document("$not", SKILLS_ENDPOINT_PATTERN));
    }

    public static final Pattern CONFIG_ENDPOINT_PATTERN = Pattern.compile("/config/");
    public static final Pattern VULN_APPS_ENDPOINT_PATTERN = Pattern.compile("^/vulnerable-apps/");
    // value of the config eval mode header that narrows a list to the Vulnerable Apps partition
    public static final String VULN_APPS_MODE = "vulnApps";
    public static final boolean USE_EVAL_TYPE_READS = Boolean.parseBoolean(
        System.getenv().getOrDefault("USE_EVAL_TYPE_READS", "true"));
    public static final String EVAL_TYPE_INDEX = "idx_context_evalType_detectedAt";
    public static final String CONFIG_DEDUPE_KEY_INDEX = "idx_dedupeKey_unique";

    public static String evalType(String contextSource, String latestApiEndpoint) {
        if (!"ENDPOINT".equalsIgnoreCase(contextSource) || latestApiEndpoint == null) {
            return null;
        }
        if (SKILLS_ENDPOINT_PATTERN.matcher(latestApiEndpoint).find()) {
            return MaliciousEventDto.EVAL_TYPE_SKILL;
        }
        if (CONFIG_ENDPOINT_PATTERN.matcher(latestApiEndpoint).find()) {
            return MaliciousEventDto.EVAL_TYPE_CONFIG;
        }
        if (VULN_APPS_ENDPOINT_PATTERN.matcher(latestApiEndpoint).find()) {
            return MaliciousEventDto.EVAL_TYPE_APP_VULN;
        }
        return null;
    }

    public static final String EVAL_TYPE_COVER_INDEX = "idx_ctx_status_detectedAt_evalType_cover";
    private static final List<String> EVAL_TYPE_COVER_FIELDS = Arrays.asList(
        "contextSource", "status", "detectedAt", MaliciousEventDto.EVAL_TYPE, "severity", "host", "category", "subCategory",
        "actor", "successfulExploit", "latestApiEndpoint", "latestApiMethod", "filterId");
    private static final Set<String> EVAL_TYPE_COVER_ACCOUNTS = ConcurrentHashMap.newKeySet();
    private static final Set<String> EVAL_TYPE_INDEX_ACCOUNTS = ConcurrentHashMap.newKeySet();

    public static final String LATEST_API_IP_INDEX = "idx_ctx_latestApiIp_status_detectedAt_evalType";
    private static final Document LATEST_API_IP_INDEX_KEYS = new Document("contextSource", 1).append("latestApiIp", 1)
        .append("status", 1).append("detectedAt", -1).append(MaliciousEventDto.EVAL_TYPE, 1);
    public static final String CASE_TIMELINE_INDEX = "idx_caseTimeline_activityType_context_detectedAt";
    private static final Document CASE_TIMELINE_INDEX_KEYS = new Document("caseTimeline.activityType", 1)
        .append("contextSource", 1).append("detectedAt", -1);

    public static Document caseTimelineIndexHint(String accountId) {
        return EVAL_TYPE_COVER_ACCOUNTS.contains(accountId) ? CASE_TIMELINE_INDEX_KEYS : null;
    }

    public static Document coverIndexHint(String accountId, Document match) {
        if (EVAL_TYPE_COVER_ACCOUNTS.contains(accountId) && "ENDPOINT".equals(fieldValue(match, "contextSource"))
            && fieldValue(match, "refId") instanceof String) {
            return new Document("refId", 1);
        }
        if (EVAL_TYPE_COVER_ACCOUNTS.contains(accountId) && fieldValue(match, "latestApiIp") != null && fieldValue(match, "contextSource") != null) {
            return LATEST_API_IP_INDEX_KEYS;
        }
        if (!USE_EVAL_TYPE_READS || !"ENDPOINT".equals(fieldValue(match, "contextSource"))) {
            return null;
        }
        if (fieldValue(match, MaliciousEventDto.EVAL_TYPE) instanceof String) {
            return evalTypeIndexHint(accountId);
        }
        if (!EVAL_TYPE_COVER_ACCOUNTS.contains(accountId) || !filtersOnlyCoverFields(match)) {
            return null;
        }
        Document keys = new Document();
        EVAL_TYPE_COVER_FIELDS.forEach(field -> keys.append(field, "detectedAt".equals(field) ? -1 : 1));
        return keys;
    }

    // The existing idx_context_detectedAt_host index, in the key order it was created with.
    private static final Document HOST_ATTRIBUTION_INDEX_KEYS = new Document("contextSource", 1).append("detectedAt", -1).append("host", 1);

    // True when the match holds an $or whose every branch is a condition on host alone (what
    // hostAttributionMatch builds), which that index can evaluate from its keys.
    static boolean hasHostAttributionOr(Document match) {
        Object or = match.get("$or");
        if (or instanceof List && !((List<?>) or).isEmpty()
            && ((List<?>) or).stream().allMatch(branch -> branch instanceof Document
                && ((Document) branch).size() == 1 && ((Document) branch).containsKey("host"))) {
            return true;
        }
        Object and = match.get("$and");
        if (and instanceof List) {
            for (Object clause : (List<?>) and) {
                if (clause instanceof Document && hasHostAttributionOr((Document) clause)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Hint for an ENDPOINT query scoped to specific hosts through hostAttributionMatch. Without it the
     * planner trials every candidate index on each cold query (2-3s for one device) and picks a plan that
     * fetches the device's documents; with it a page and its count read index keys only (measured on 115k
     * events: find 21s -> ~35ms, count 36s -> ~80ms for one device; count 30s -> ~3.5s for 600 hosts).
     * Gated like the other hints on the account's indexes having been ensured; uses an existing index.
     */
    public static Document hostAttributionHint(String accountId, Document match) {
        if (EVAL_TYPE_COVER_ACCOUNTS.contains(accountId) && "ENDPOINT".equals(fieldValue(match, "contextSource"))
            && (hasHostAttributionOr(match) || fieldValue(match, "host") instanceof Pattern)) {
            return HOST_ATTRIBUTION_INDEX_KEYS;
        }
        return null;
    }

    public static Document detectedAtOrderedHint(String accountId, Document match) {
        if (fieldValue(match, "refId") instanceof String) {
            return coverIndexHint(accountId, match);
        }
        if (fieldValue(match, "latestApiIp") == null && !(fieldValue(match, MaliciousEventDto.EVAL_TYPE) instanceof String)
            && !(fieldValue(match, "status") instanceof String)) {
            Object hosts = fieldValue(match, "host");
            if (EVAL_TYPE_COVER_ACCOUNTS.contains(accountId) && "ENDPOINT".equals(fieldValue(match, "contextSource"))
                && hosts instanceof Document && ((Document) hosts).get("$in") instanceof List
                && filtersOnlyCoverFields(match)) {
                return new Document("contextSource", 1).append("detectedAt", -1).append("host", 1);
            }
            return hostAttributionHint(accountId, match);
        }
        return coverIndexHint(accountId, match);
    }

    public static Document evalTypeIndexHint(String accountId) {
        if (!USE_EVAL_TYPE_READS || !EVAL_TYPE_INDEX_ACCOUNTS.contains(accountId)) {
            return null;
        }
        return new Document("contextSource", 1).append(MaliciousEventDto.EVAL_TYPE, 1).append("detectedAt", -1);
    }

    public static <T> AggregateIterable<T> withHint(AggregateIterable<T> iterable, Document hint) {
        return hint == null ? iterable : iterable.hint(hint);
    }

    static Object fieldValue(Document match, String field) {
        if (match.containsKey(field)) {
            return match.get(field);
        }
        Object and = match.get("$and");
        if (and instanceof List) {
            for (Object clause : (List<?>) and) {
                Object value = clause instanceof Document ? fieldValue((Document) clause, field) : null;
                if (value != null) {
                    return value;
                }
            }
        }
        return null;
    }

    static boolean filtersOnlyCoverFields(Document match) {
        for (Map.Entry<String, Object> condition : match.entrySet()) {
            if ("$and".equals(condition.getKey())) {
                for (Object clause : (List<?>) condition.getValue()) {
                    if (!(clause instanceof Document) || !filtersOnlyCoverFields((Document) clause)) {
                        return false;
                    }
                }
            } else if (!EVAL_TYPE_COVER_FIELDS.contains(condition.getKey())) {
                return false;
            }
        }
        return true;
    }

    public static String configDedupeKey(String host, String actor, String category, String latestApiEndpoint) {
        return String.join("|", Objects.toString(host, ""), Objects.toString(actor, ""),
            Objects.toString(category, ""), Objects.toString(latestApiEndpoint, ""));
    }

    // Skills Evaluations / Misconfigured Settings partitions — Atlas (ENDPOINT) only. An event
    // belongs to Skills Evaluations iff latestApiEndpoint starts with "/skills/"; it belongs to
    // Misconfigured Settings iff latestApiEndpoint contains "/config/" (e.g.
    // "/codex/config/mcp_servers.computer-use.command" — the agent name prefix varies, so this
    // isn't anchored to the start like the skills pattern). Each mode independently narrows to
    // just its own partition ("only") or excludes it ("exclude") — Active sets both to "exclude"
    // so neither shows up there. Returns the conditions to AND onto a match; empty for other
    // contexts or when no mode is set.
    public static List<Document> evaluationModeConditions(String contextSource, String skillEvalMode, String configEvalMode) {
        List<Document> conditions = new ArrayList<>();
        if (!"ENDPOINT".equalsIgnoreCase(contextSource)) {
            return conditions;
        }
        if (USE_EVAL_TYPE_READS) {
            return evalTypeConditions(skillEvalMode, configEvalMode);
        }
        if ("only".equalsIgnoreCase(skillEvalMode)) {
            conditions.add(new Document("latestApiEndpoint", SKILLS_ENDPOINT_PATTERN));
        } else if ("exclude".equalsIgnoreCase(skillEvalMode)) {
            conditions.add(new Document("latestApiEndpoint", new Document("$not", SKILLS_ENDPOINT_PATTERN)));
        }
        if ("only".equalsIgnoreCase(configEvalMode)) {
            conditions.add(new Document("latestApiEndpoint", CONFIG_ENDPOINT_PATTERN));
        } else if ("exclude".equalsIgnoreCase(configEvalMode)) {
            conditions.add(new Document("latestApiEndpoint", new Document("$not", CONFIG_ENDPOINT_PATTERN)));
            conditions.add(new Document("latestApiEndpoint", new Document("$not", VULN_APPS_ENDPOINT_PATTERN)));
        } else if (VULN_APPS_MODE.equalsIgnoreCase(configEvalMode)) {
            conditions.add(new Document("latestApiEndpoint", VULN_APPS_ENDPOINT_PATTERN));
        }
        return conditions;
    }

    static List<Document> evalTypeConditions(String skillEvalMode, String configEvalMode) {
        List<Document> conditions = new ArrayList<>();
        List<String> excluded = new ArrayList<>();
        if ("only".equalsIgnoreCase(skillEvalMode)) {
            conditions.add(new Document(MaliciousEventDto.EVAL_TYPE, MaliciousEventDto.EVAL_TYPE_SKILL));
        } else if ("exclude".equalsIgnoreCase(skillEvalMode)) {
            excluded.add(MaliciousEventDto.EVAL_TYPE_SKILL);
        }
        if ("only".equalsIgnoreCase(configEvalMode)) {
            conditions.add(new Document(MaliciousEventDto.EVAL_TYPE, MaliciousEventDto.EVAL_TYPE_CONFIG));
        } else if ("exclude".equalsIgnoreCase(configEvalMode)) {
            // Active shows neither misconfigured settings nor vulnerable apps
            excluded.add(MaliciousEventDto.EVAL_TYPE_CONFIG);
            excluded.add(MaliciousEventDto.EVAL_TYPE_APP_VULN);
        } else if (VULN_APPS_MODE.equalsIgnoreCase(configEvalMode)) {
            conditions.add(new Document(MaliciousEventDto.EVAL_TYPE, MaliciousEventDto.EVAL_TYPE_APP_VULN));
        }
        if (!excluded.isEmpty()) {
            conditions.add(new Document(MaliciousEventDto.EVAL_TYPE, new Document("$nin", excluded)));
        }
        return conditions;
    }

    private static Document configScanDedupeKey() {
        Document isConfigEvent = new Document("$regexMatch",
            new Document("input", new Document("$ifNull", Arrays.asList("$latestApiEndpoint", "")))
                .append("regex", "/config/"));

        return new Document("$cond", Arrays.asList(
            isConfigEvent,
            new Document("host", "$host").append("actor", "$actor").append("category", "$category")
                .append("latestApiEndpoint", "$latestApiEndpoint"),
            new Document("uniqueId", "$_id")));
    }

    private static final List<String> CONFIG_SCAN_DEDUPE_FIELDS = Arrays.asList(
        "host", "category", "subCategory", "status", "severity", "detectedAt", "successfulExploit");

    // Collapses repeated config-scan findings to the latest one per {host, actor, category, setting}; every other
    // event stays its own row. Only the (few) /config/ events are sorted and grouped: the rest are projected to the
    // same shape and the deduped config events are unioned back in, so no group is built per event.
    // precedingStages are the caller's stages so far, replayed for the config branch.
    public static List<Document> configScanDedupeStages(List<Document> precedingStages, String contextSource) {
        if (USE_EVAL_TYPE_READS || !"ENDPOINT".equalsIgnoreCase(contextSource)) {
            return Collections.emptyList();
        }

        Document passThrough = new Document("_id", new Document("uniqueId", "$_id"));
        Document latestPerSetting = new Document("_id", new Document("host", "$host").append("actor", "$actor")
            .append("category", "$category").append("latestApiEndpoint", "$latestApiEndpoint"));
        for (String field : CONFIG_SCAN_DEDUPE_FIELDS) {
            // $first gives null for a missing field, so the pass-through does too
            passThrough.append(field, new Document("$ifNull", Arrays.asList("$" + field, null)));
            latestPerSetting.append(field, new Document("$first", "$" + field));
        }

        List<Document> configBranch = new ArrayList<>(precedingStages);
        configBranch.add(new Document("$match", new Document("latestApiEndpoint", CONFIG_ENDPOINT_PATTERN)));
        configBranch.add(new Document("$sort", new Document("detectedAt", -1)));
        configBranch.add(new Document("$group", latestPerSetting));

        return Arrays.asList(
            new Document("$match", new Document("latestApiEndpoint", new Document("$not", CONFIG_ENDPOINT_PATTERN))),
            new Document("$project", passThrough),
            new Document("$unionWith", new Document("coll", MongoDBCollection.ThreatDetection.MALICIOUS_EVENTS)
                .append("pipeline", configBranch)));
    }

    public static List<Document> configScanLatestDocStages(String contextSource) {
        if (!"ENDPOINT".equalsIgnoreCase(contextSource)) {
            return Collections.emptyList();
        }

        return Arrays.asList(
            new Document("$sort", new Document("detectedAt", -1)),
            new Document("$group",
                new Document("_id", configScanDedupeKey()).append("doc", new Document("$first", "$$ROOT"))),
            new Document("$replaceRoot", new Document("newRoot", "$doc")),
            new Document("$sort", new Document("detectedAt", -1)));
    }

    // An event's case history as the proto the dashboard reads, oldest first; empty for events with none.
    public static List<ListMaliciousRequestsResponse.CaseActivity> caseActivities(MaliciousEventDto event) {
        List<ListMaliciousRequestsResponse.CaseActivity> out = new ArrayList<>();
        if (event.getCaseTimeline() == null) {
            return out;
        }
        for (MaliciousEventDto.CaseActivity c : event.getCaseTimeline()) {
            out.add(ListMaliciousRequestsResponse.CaseActivity.newBuilder()
                .setTimestamp(c.getTimestamp())
                .setUpdatedBy(c.getUpdatedBy() != null ? c.getUpdatedBy() : "")
                .setActivityType(c.getActivityType() != null ? c.getActivityType() : "")
                .setStatus(c.getStatus() != null ? c.getStatus() : "")
                .setOwner(c.getOwner() != null ? c.getOwner() : "")
                .setNotes(c.getNotes() != null ? c.getNotes() : "")
                .build());
        }
        return out;
    }

    public static boolean isAgenticOrEndpointContext(String contextSource) {
        if (contextSource == null || contextSource.isEmpty()) {
            return false;
        }
        String contextSourceUpper = contextSource.toUpperCase();
        return CONTEXT_SOURCE.AGENTIC.name().equals(contextSourceUpper)
                || CONTEXT_SOURCE.ENDPOINT.name().equals(contextSourceUpper);
    }

    public static String fetchMetadataString(String metadataStr) {
        return metadataJson(parseMetadata(metadataStr));
    }

    public static Metadata parseMetadata(String metadataStr) {
        if (metadataStr == null || metadataStr.isEmpty()) {
            return null;
        }

        Metadata.Builder metadataBuilder = Metadata.newBuilder();
        try {
            TextFormat.getParser().merge(metadataStr, metadataBuilder);
        } catch (Exception e) {
            return null;
        }
        return metadataBuilder.build();
    }

    public static String metadataJson(Metadata metadataProto) {
        if (metadataProto == null) {
            return "";
        }
        return ProtoMessageUtils.toString(metadataProto).orElse("");
    }

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private static final Pattern CONFIG_CONTENT_TAIL = Pattern.compile("\"config_content\"\\s*:\\s*\"([\\s\\S]*)\"\\s*}\\s*$");
    private static final Pattern EVIDENCE_FIELD = Pattern.compile("\"evidence\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern MESSAGE_FIELD = Pattern.compile("\"message\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    public static String repairConfigScanPayload(String requestPayload) {
        if (requestPayload == null || requestPayload.isEmpty()) {
            return requestPayload;
        }

        try {
            OBJECT_MAPPER.readTree(requestPayload);
            return requestPayload;
        } catch (Exception e) {
            // fall through to repair
        }

        Map<String, Object> repaired = new LinkedHashMap<>();
        tryExtractField(EVIDENCE_FIELD, requestPayload).ifPresent(v -> repaired.put("evidence", v));
        tryExtractField(MESSAGE_FIELD, requestPayload).ifPresent(v -> repaired.put("message", v));
        extractConfigContentTail(requestPayload).ifPresent(v -> repaired.put("config_content", v));

        if (repaired.isEmpty()) {
            return requestPayload;
        }

        try {
            return OBJECT_MAPPER.writeValueAsString(repaired);
        } catch (Exception e) {
            return requestPayload;
        }
    }

    private static Optional<String> extractConfigContentTail(String text) {
        Matcher m = CONFIG_CONTENT_TAIL.matcher(text);
        if (!m.find()) {
            return Optional.empty();
        }
        String rawTail = m.group(1);
        Optional<String> exact = readFullJsonString(rawTail);
        if (exact.isPresent()) {
            return exact;
        }
        // rawTail may contain a bare (unescaped) " left behind by a redaction
        // marker. Escape every such quote so the whole tail reads as one
        // string again, then try the strict parse a second time.
        String reescaped = rawTail.replaceAll("(?<!\\\\)\"", "\\\\\"");
        return readFullJsonString(reescaped);
    }

    // Parses rawTail as a JSON string value, but only succeeds if rawTail is
    // ENTIRELY consumed by that one string. Plain readValue(json, String.class)
    // stops at the first closing quote and ignores anything after it, so a bare
    // quote mid-string makes it return a truncated prefix instead of failing.
    private static Optional<String> readFullJsonString(String rawTail) {
        try (JsonParser parser = OBJECT_MAPPER.getFactory().createParser("\"" + rawTail + "\"")) {
            if (parser.nextToken() != JsonToken.VALUE_STRING) {
                return Optional.empty();
            }
            String value = parser.getValueAsString();
            if (parser.nextToken() != null) {
                return Optional.empty(); // something remains after the string closed, reject instead of truncating
            }
            return Optional.ofNullable(value);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private static Optional<String> tryExtractField(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        if (!m.find()) {
            return Optional.empty();
        }
        try {
            return Optional.of(OBJECT_MAPPER.readValue("\"" + m.group(1) + "\"", String.class));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    public static String repairConfigScanEnvelope(String envelope) {
        if (envelope == null || envelope.isEmpty()) {
            return envelope;
        }

        Map<String, Object> fields;
        try {
            fields = OBJECT_MAPPER.readValue(envelope, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            return envelope;   
        }

        Object requestPayload = fields.get("requestPayload");
        if (!(requestPayload instanceof String)) {
            return envelope;
        }

        String repairedRequestPayload = repairConfigScanPayload((String) requestPayload);
        if (repairedRequestPayload.equals(requestPayload)) {
            return envelope;
        }

        fields.put("requestPayload", repairedRequestPayload);
        try {
            return OBJECT_MAPPER.writeValueAsString(fields);
        } catch (Exception e) {
            return envelope;
        }
    }

    // Guardrail activities from one Bedrock caller repeating the same prompt (an agent re-sends it on
    // every step, tripping the same policies each time) within this gap of each other are one activity.
    public static final long ACTIVITY_GROUP_GAP_SECONDS = 20 * 60;
    public static final String ACTIVITY_GROUP_INDEX = "idx_groupKey_detectedAt";
    public static final Bson ACTIVITY_GROUP_INDEX_KEYS = Indexes.ascending("groupKey", "detectedAt");
    private static final String BEDROCK_IDENTITY_ARN_HEADER = "bedrock-identity-arn";
    private static final Set<String> GROUPED_ACTIVITY_ACCOUNTS = parseAccountList(
        System.getenv().getOrDefault("AKTO_GROUPED_ACTIVITY_ACCOUNTS", "1703087742,1726615470"));

    private static Set<String> parseAccountList(String csv) {
        Set<String> accounts = new HashSet<>();
        for (String id : csv.split(",")) {
            if (!id.trim().isEmpty()) {
                accounts.add(id.trim());
            }
        }
        return accounts;
    }

    /**
     * Pipeline stages that turn matching events into activity rows. Events with the same groupKey whose
     * detectedAt is within ACTIVITY_GROUP_GAP_SECONDS of the previous one form one row: the latest event,
     * plus groupCount, groupFirstDetectedAt, groupEventIds (every event in it, so actions on the row reach
     * exactly the events the current filters grouped) and groupFilterIds (the policies they tripped).
     * Events without a groupKey stay one row each. The stored payload is dropped first; the list never
     * returns it and it is most of each event's size.
     */
    public static List<Document> activityGroupStages(Document query) {
        Document hasKey = new Document("$eq", Arrays.asList(new Document("$type", "$groupKey"), "string"));
        Document byKeyOldestFirst = new Document("partitionBy", "$groupKey").append("sortBy", new Document("detectedAt", 1));
        return Arrays.asList(
            new Document("$match", query),
            new Document("$unset", "latestApiOrig"),
            new Document("$setWindowFields", new Document(byKeyOldestFirst).append("output", new Document("prevDetectedAt",
                new Document("$shift", new Document("output", "$detectedAt").append("by", -1))))),
            new Document("$set", new Document("startsActivity", new Document("$cond", Arrays.asList(
                new Document("$or", Arrays.asList(
                    new Document("$not", Arrays.asList(hasKey)),
                    new Document("$eq", Arrays.asList("$prevDetectedAt", null)),
                    new Document("$gt", Arrays.asList(new Document("$subtract", Arrays.asList("$detectedAt", "$prevDetectedAt")),
                        ACTIVITY_GROUP_GAP_SECONDS)))),
                1, 0)))),
            new Document("$setWindowFields", new Document(byKeyOldestFirst).append("output", new Document("activityNo",
                new Document("$sum", "$startsActivity").append("window", new Document("documents", Arrays.asList("unbounded", "current")))))),
            new Document("$sort", new Document("detectedAt", -1)),
            new Document("$group", new Document("_id", new Document("$cond", Arrays.asList(hasKey,
                    new Document("groupKey", "$groupKey").append("activityNo", "$activityNo"), "$_id")))
                .append("doc", new Document("$first", "$$ROOT"))
                .append("groupCount", new Document("$sum", 1))
                .append("groupFirstDetectedAt", new Document("$min", "$detectedAt"))
                .append("groupEventIds", new Document("$push", "$_id"))
                .append("groupFilterIds", new Document("$addToSet", "$filterId"))),
            new Document("$replaceRoot", new Document("newRoot", new Document("$mergeObjects", Arrays.asList("$doc",
                new Document("groupCount", "$groupCount").append("groupFirstDetectedAt", "$groupFirstDetectedAt")
                    .append("groupEventIds", "$groupEventIds").append("groupFilterIds", "$groupFilterIds"))))),
            new Document("$unset", Arrays.asList("prevDetectedAt", "startsActivity", "activityNo"))
        );
    }

    /** Whether repeated Bedrock activities are grouped for this account (opt-in per account). */
    public static boolean groupsActivities(String accountId) {
        return accountId != null && GROUPED_ACTIVITY_ACCOUNTS.contains(accountId);
    }

    /**
     * Grouping key of a guardrail activity: the Bedrock caller ARN (bedrock-identity-arn request header)
     * plus the normalized prompt (requestPayload) of its stored envelope. Null when the envelope carries
     * no ARN, so only Bedrock activities are ever grouped.
     */
    public static String activityGroupKey(String envelope) {
        if (envelope == null || envelope.isEmpty()) {
            return null;
        }
        try {
            Map<String, Object> fields = OBJECT_MAPPER.readValue(envelope, new TypeReference<Map<String, Object>>() {});
            Object prompt = fields.get("requestPayload");
            Object headers = fields.get("requestHeaders");
            if (!(prompt instanceof String) || ((String) prompt).isEmpty() || !(headers instanceof String)) {
                return null;
            }
            Map<String, Object> headerMap = OBJECT_MAPPER.readValue((String) headers, new TypeReference<Map<String, Object>>() {});
            Object arn = null;
            for (Map.Entry<String, Object> header : headerMap.entrySet()) {
                if (BEDROCK_IDENTITY_ARN_HEADER.equalsIgnoreCase(header.getKey())) {
                    arn = header.getValue();
                }
            }
            if (!(arn instanceof String) || ((String) arn).isEmpty()) {
                return null;
            }
            return UUID.nameUUIDFromBytes((arn + "\n" + normalizePrompt((String) prompt)).getBytes(StandardCharsets.UTF_8)).toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static final Pattern REDACTION_MARKER = Pattern.compile("\\[[a-z_]*redacted[a-z_]*\\]");
    private static final Pattern LONG_ID = Pattern.compile("\\b[0-9a-f]{8}(-?[0-9a-f]{4}){3}-?[0-9a-f]{12}\\b|\\b[0-9a-f]{12,}\\b");
    private static final Pattern NOT_LETTERS = Pattern.compile("[^a-z]+");
    private static final int PROMPT_WORDS_COMPARED = 40;

    // An agent's repeated prompt differs only in what it fills in on each step (turn numbers, ids,
    // redacted values, the data it pastes after its instructions), so only the words of its opening
    // are compared: same opening words in the same order is the same prompt.
    static String normalizePrompt(String prompt) {
        String text = prompt.toLowerCase(Locale.ROOT);
        text = REDACTION_MARKER.matcher(text).replaceAll(" ");
        text = LONG_ID.matcher(text).replaceAll(" ");
        String words = NOT_LETTERS.matcher(text).replaceAll(" ").trim();
        // No words left (only numbers or ids): compare the prompt as it is rather than as empty.
        if (words.isEmpty()) return prompt;
        String[] split = words.split(" ", PROMPT_WORDS_COMPARED + 1);
        return split.length <= PROMPT_WORDS_COMPARED ? words : String.join(" ", Arrays.copyOf(split, PROMPT_WORDS_COMPARED));
    }

    public static void createIndexIfAbsent(String accountId, MaliciousEventDao maliciousEventDao) {
        // Get the collection from DAO - this will create the collection if it doesn't exist
        MongoCollection<?> collection = maliciousEventDao.getCollection(accountId);

        Set<String> existingIndexes = new HashSet<>();
        try (MongoCursor<Document> cursor = collection.listIndexes().iterator()) {
            while (cursor.hasNext()) {
                Document index = cursor.next();
                existingIndexes.add(index.get("name", ""));
            }
        }

        Map<String, Bson> requiredIndexes = new HashMap<>();
        requiredIndexes.put("detectedAt_1", Indexes.ascending("detectedAt"));
        requiredIndexes.put("status_1", Indexes.ascending("status"));
        requiredIndexes.put("detectedAt_-1", Indexes.descending("detectedAt"));
        requiredIndexes.put("country_1_detectedAt_-1", Indexes.compoundIndex(Indexes.ascending("country"), Indexes.descending("detectedAt")));
        requiredIndexes.put("detectedAt_1_category_1_subCategory_1", Indexes.ascending("detectedAt", "category", "subCategory"));
        requiredIndexes.put("severity_1_detectedAt_1", Indexes.ascending("severity", "detectedAt"));
        requiredIndexes.put("detectedAt_-1_actor_1", Indexes.compoundIndex(Indexes.descending("detectedAt"), Indexes.ascending("actor")));
        requiredIndexes.put("actor_1_detectedAt_-1", Indexes.compoundIndex(Indexes.ascending("actor"), Indexes.descending("detectedAt")));
        requiredIndexes.put("filterId_1", Indexes.ascending("filterId"));
        requiredIndexes.put("contextSource_1_filterId_1_detectedAt_-1", Indexes.compoundIndex(Indexes.ascending("contextSource"), Indexes.ascending("filterId"), Indexes.descending("detectedAt")));
        requiredIndexes.put("contextSource_1_detectedAt_-1", Indexes.compoundIndex(Indexes.ascending("contextSource"), Indexes.descending("detectedAt")));
        requiredIndexes.put("idx_host", Indexes.ascending("host"));
        requiredIndexes.put("idx_detectedAt_host", Indexes.compoundIndex(Indexes.descending("detectedAt"), Indexes.ascending("host")));
        requiredIndexes.put("idx_detectedAt_latestApiEndpoint", Indexes.compoundIndex(Indexes.descending("detectedAt"), Indexes.ascending("latestApiEndpoint")));
        requiredIndexes.put("idx_context_detectedAt_severity", Indexes.compoundIndex(Indexes.ascending("contextSource"), Indexes.descending("detectedAt"), Indexes.ascending("severity")));
        requiredIndexes.put("idx_context_detectedAt_status", Indexes.compoundIndex(Indexes.ascending("contextSource"), Indexes.descending("detectedAt"), Indexes.ascending("status")));
        requiredIndexes.put(LATEST_API_IP_INDEX, LATEST_API_IP_INDEX_KEYS);
        requiredIndexes.put(CASE_TIMELINE_INDEX, CASE_TIMELINE_INDEX_KEYS);
        requiredIndexes.put("idx_detected_context_actor_country", Indexes.compoundIndex(Indexes.descending("detectedAt"), Indexes.ascending("contextSource"), Indexes.ascending("filterId"), Indexes.ascending("actor"), Indexes.ascending("country")));
        requiredIndexes.put("idx_refId", Indexes.ascending("refId"));
        requiredIndexes.put("idx_context_detectedAt_host", Indexes.compoundIndex(Indexes.ascending("contextSource"), Indexes.descending("detectedAt"), Indexes.ascending("host")));
        requiredIndexes.put("idx_context_detectedAt_latestApiEndpoint", Indexes.compoundIndex(Indexes.ascending("contextSource"), Indexes.descending("detectedAt"), Indexes.ascending("latestApiEndpoint")));
        requiredIndexes.put("idx_context_detectedAt_category_subCategory", Indexes.compoundIndex(Indexes.ascending("contextSource"), Indexes.descending("detectedAt"), Indexes.ascending("category"), Indexes.ascending("subCategory")));
        // Lets the Active tab count and its skills/config exclusion count be answered from index keys alone.
        requiredIndexes.put("idx_ctx_status_detected_endpoint", Indexes.compoundIndex(Indexes.ascending("contextSource"), Indexes.ascending("status"), Indexes.descending("detectedAt"), Indexes.ascending("latestApiEndpoint")));
        requiredIndexes.put(EVAL_TYPE_COVER_INDEX, Indexes.compoundIndex(
            Indexes.ascending("contextSource", "status"), Indexes.descending("detectedAt"),
            Indexes.ascending(EVAL_TYPE_COVER_FIELDS.subList(3, EVAL_TYPE_COVER_FIELDS.size()))));

        for (Map.Entry<String, Bson> entry : requiredIndexes.entrySet()) {
            if (!existingIndexes.contains(entry.getKey())) {
                collection.createIndex(entry.getValue(), new IndexOptions().name(entry.getKey()));
            }
        }
        EVAL_TYPE_COVER_ACCOUNTS.add(accountId);

        // Only accounts that group activities have keyed events; partial so it stays small.
        if (groupsActivities(accountId) && !existingIndexes.contains(ACTIVITY_GROUP_INDEX)) {
            collection.createIndex(ACTIVITY_GROUP_INDEX_KEYS, new IndexOptions().name(ACTIVITY_GROUP_INDEX)
                .partialFilterExpression(new Document("groupKey", new Document("$type", "string"))));
        }

        if (!existingIndexes.contains(EVAL_TYPE_INDEX)) {
            collection.createIndex(Indexes.compoundIndex(Indexes.ascending("contextSource"), Indexes.ascending(MaliciousEventDto.EVAL_TYPE), Indexes.descending("detectedAt")),
                new IndexOptions().name(EVAL_TYPE_INDEX)
                    .partialFilterExpression(new Document(MaliciousEventDto.EVAL_TYPE, new Document("$exists", true))));
        }
        EVAL_TYPE_INDEX_ACCOUNTS.add(accountId);

        if (!existingIndexes.contains(CONFIG_DEDUPE_KEY_INDEX)) {
            createDedupeKeyIndex(collection);
        }
    }

    public static Document utcDayStart() {
        return new Document("$subtract", Arrays.asList("$detectedAt", new Document("$mod", Arrays.asList("$detectedAt", 86400))));
    }

    public static void createDedupeKeyIndex(MongoCollection<?> collection) {
        collection.createIndex(Indexes.ascending(MaliciousEventDto.DEDUPE_KEY),
            new IndexOptions().name(CONFIG_DEDUPE_KEY_INDEX).unique(true)
                .partialFilterExpression(new Document(MaliciousEventDto.DEDUPE_KEY, new Document("$type", "string"))));
    }

    private static final String INSTALLER_MESSAGE_ID_HEADER = "x-akto-installer-akto_message_id";
    public static final String TRACE_ID_INDEX = "idx_traceId";
    public static final Document TRACE_ID_INDEX_KEYS = new Document(MaliciousEventDto.TRACE_ID, 1);
    private static final Set<String> TRACE_ID_INDEX_ACCOUNTS = ConcurrentHashMap.newKeySet();

    public static String traceId(String envelope) {
        if (envelope == null || envelope.isEmpty()) {
            return null;
        }
        try {
            Map<String, Object> fields = OBJECT_MAPPER.readValue(envelope, new TypeReference<Map<String, Object>>() {});
            Object headers = fields.get("requestHeaders");
            if (!(headers instanceof String)) {
                return null;
            }
            Map<String, Object> headerMap = OBJECT_MAPPER.readValue((String) headers, new TypeReference<Map<String, Object>>() {});
            Object value = null;
            for (Map.Entry<String, Object> header : headerMap.entrySet()) {
                if (INSTALLER_MESSAGE_ID_HEADER.equalsIgnoreCase(header.getKey())) {
                    value = header.getValue();
                }
            }
            return value instanceof String && !((String) value).isEmpty() ? (String) value : null;
        } catch (Exception e) {
            return null;
        }
    }

    public static final String ATLAS_OVERVIEW_INDEX = "idx_atlas_overview_v1";

    public static Document indexKeys(MongoCollection<?> collection, String indexName) {
        try (MongoCursor<Document> cursor = collection.listIndexes().iterator()) {
            while (cursor.hasNext()) {
                Document index = cursor.next();
                if (indexName.equals(index.getString("name"))) {
                    return index.get("key", Document.class);
                }
            }
        }
        return null;
    }

    public static void ensureTraceIdIndex(String accountId, MaliciousEventDao maliciousEventDao) {
        if (TRACE_ID_INDEX_ACCOUNTS.contains(accountId)) {
            return;
        }
        MongoCollection<?> collection = maliciousEventDao.getCollection(accountId);
        boolean exists = false;
        try (MongoCursor<Document> cursor = collection.listIndexes().iterator()) {
            while (cursor.hasNext()) {
                if (TRACE_ID_INDEX.equals(cursor.next().get("name", ""))) {
                    exists = true;
                }
            }
        }
        if (!exists) {
            collection.createIndex(TRACE_ID_INDEX_KEYS, new IndexOptions().name(TRACE_ID_INDEX).sparse(true));
        }
        TRACE_ID_INDEX_ACCOUNTS.add(accountId);
    }

}
