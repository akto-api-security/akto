package com.akto.service.guardrails;

import com.akto.action.threat_detection.DashboardMaliciousEvent;
import com.akto.dao.context.Context;
import com.akto.dto.threat_detection_backend.MaliciousEventDto.Status;
import com.akto.dto.ApiCollection;
import com.akto.service.atlas.AtlasPeopleService;
import com.akto.service.atlas.AtlasToolRow;
import com.akto.service.atlas.AtlasAssetStatusService;
import com.akto.service.atlas.AtlasAssetStatus;
import com.akto.service.insights.HostCollectionResolver;
import com.akto.service.insights.InsightDataBundle;
import com.akto.service.insights.InsightId;
import com.akto.service.insights.InsightProvider;
import com.akto.service.insights.InsightResult;
import com.akto.service.insights.InsightRoutes;
import com.akto.service.insights.InsightUtil;
import com.akto.service.insights.providers.AlertFatigueProvider;
import com.akto.service.insights.providers.CredentialExposureProvider;
import com.akto.service.insights.providers.MaliciousSkillsInUseProvider;
import com.akto.service.insights.providers.PromptInjectionRepeatsProvider;
import com.akto.service.insights.providers.RiskyConfigSettingsProvider;
import com.akto.service.insights.providers.SkillEvaluationConcentrationProvider;
import com.akto.service.insights.providers.ViolationSpikeProvider;
import com.akto.service.insights.providers.ViolationsPilingUpProvider;
import com.akto.util.AgenticObserveUtil;
import com.akto.util.Constants;
import com.akto.util.Pair;
import com.mongodb.BasicDBObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

public class AtlasGuardrailsOverviewService {

    private static final int TOP_ROWS_LIMIT = 10;
    private static final int ATTENTION_ROWS_LIMIT = 5;
    private static final List<InsightProvider> ATTENTION_PROVIDERS = Arrays.asList(new ViolationsPilingUpProvider(),
            new MaliciousSkillsInUseProvider(), new RiskyConfigSettingsProvider(), new ViolationSpikeProvider());
    private static final List<InsightProvider> DETAIL_ATTENTION_PROVIDERS = Arrays.asList(new AlertFatigueProvider(),
            new PromptInjectionRepeatsProvider(), new CredentialExposureProvider());
    private static final String UNATTRIBUTED_ACTOR = "(unattributed)";

    public BasicDBObject buildTriage(InsightDataBundle bundle) {
        BasicDBObject triage = new BasicDBObject();
        triage.put("periodDays", AtlasGuardrailUtils.periodDays(bundle));
        triage.put("staleAfterHours", AtlasGuardrailUtils.TRIAGE_TARGET_HOURS);
        List<DashboardMaliciousEvent> events = AtlasGuardrailUtils.currentCaseEvents(bundle);
        if (events == null) return triage;
        List<DashboardMaliciousEvent> current = AtlasGuardrailUtils.collapseConfigFindings(events);

        List<BasicDBObject> statuses = new ArrayList<>();
        statuses.add(AtlasGuardrailUtils.triageStatus("OPEN", "Open", current.stream().filter(AtlasGuardrailUtils::isOpen).mapToLong(AtlasGuardrailUtils::eventCount).sum()));
        statuses.add(AtlasGuardrailUtils.triageStatus("IN_REVIEW", "In review", AtlasGuardrailUtils.countWithStatus(current, Status.UNDER_REVIEW)));
        statuses.add(AtlasGuardrailUtils.triageStatus("ASSIGNED", "Assigned", current.stream().filter(e -> !AtlasGuardrailUtils.isUnassigned(e.getCaseOwner())).mapToLong(AtlasGuardrailUtils::eventCount).sum()));
        statuses.add(AtlasGuardrailUtils.triageStatus("TICKETED", "Ticketed", current.stream().filter(AtlasGuardrailUtils::hasTicket).mapToLong(AtlasGuardrailUtils::eventCount).sum()));
        statuses.add(AtlasGuardrailUtils.triageStatus("IGNORED", "Ignored", AtlasGuardrailUtils.countWithStatus(current, Status.IGNORED)));
        triage.put("statuses", statuses);

        long staleBefore = Context.now() - AtlasGuardrailUtils.TRIAGE_TARGET_HOURS * 3600L;
        triage.put("staleCriticalUnassigned", current.stream()
                .filter(e -> AtlasGuardrailUtils.isOpenCriticalUnassigned(e) && e.getTimestamp() < staleBefore)
                .mapToLong(AtlasGuardrailUtils::eventCount).sum());
        return triage;
    }

    private List<Long> dayStarts(InsightDataBundle bundle, List<DashboardMaliciousEvent> events) {
        long endTs = Math.min(bundle.ctx.getEndTs(), Context.now());
        long startTs = bundle.ctx.getStartTs();
        if (startTs <= 0) {
            if (events == null || events.isEmpty()) return Collections.emptyList();
            startTs = events.stream().mapToLong(DashboardMaliciousEvent::getTimestamp).min().getAsLong();
        }
        List<Long> days = new ArrayList<>();
        for (long day = startTs - startTs % Constants.ONE_DAY_TIMESTAMP; day <= endTs; day += Constants.ONE_DAY_TIMESTAMP) {
            days.add(day);
        }
        return days;
    }

    public BasicDBObject buildDecisions(InsightDataBundle bundle) {
        BasicDBObject response = new BasicDBObject();
        List<BasicDBObject> days = new ArrayList<>();
        response.put("days", days);
        List<DashboardMaliciousEvent> events = AtlasGuardrailUtils.currentPeriodEvents(bundle);
        if (events == null) return response;
        List<DashboardMaliciousEvent> current = AtlasGuardrailUtils.collapseConfigFindings(events);

        List<Long> starts = dayStarts(bundle, current);
        if (starts.isEmpty()) return response;

        Map<Long, BasicDBObject> byDay = new HashMap<>();
        for (Long day : starts) {
            BasicDBObject point = new BasicDBObject("ts", day).append("blocked", 0L).append("approval", 0L).append("alerted", 0L);
            byDay.put(day, point);
            days.add(point);
        }
        for (DashboardMaliciousEvent e : current) {
            BasicDBObject point = byDay.get(e.getTimestamp() - e.getTimestamp() % Constants.ONE_DAY_TIMESTAMP);
            if (point == null) continue;
            String decision = AtlasGuardrailUtils.BEHAVIOUR_BLOCK.equalsIgnoreCase(e.getBehaviour()) ? "blocked"
                    : AtlasGuardrailUtils.BEHAVIOUR_APPROVAL.equalsIgnoreCase(e.getBehaviour()) ? "approval" : "alerted";
            point.put(decision, point.getLong(decision) + AtlasGuardrailUtils.eventCount(e));
        }
        return response;
    }

    public BasicDBObject buildPolicies(InsightDataBundle bundle) {
        BasicDBObject response = new BasicDBObject();
        List<DashboardMaliciousEvent> events = AtlasGuardrailUtils.currentPeriodEvents(bundle, false);
        if (events == null) return response;
        List<DashboardMaliciousEvent> current = AtlasGuardrailUtils.collapseConfigFindings(events);
        List<Long> starts = dayStarts(bundle, current);
        int nDays = starts.size();
        Map<Long, Integer> dayIndex = new HashMap<>();
        for (int i = 0; i < nDays; i++) dayIndex.put(starts.get(i), i);

        Map<String, BasicDBObject> byPolicy = new LinkedHashMap<>();
        for (DashboardMaliciousEvent e : current) {
            boolean misconfigured = AtlasGuardrailUtils.isConfigFinding(e);
            boolean skill = !misconfigured && AtlasGuardrailUtils.isSkillFinding(e);
            String policy = misconfigured ? "" : (e.getFilterId() == null ? "" : e.getFilterId());
            BasicDBObject row = byPolicy.computeIfAbsent(misconfigured + "|" + skill + "|" + policy, k -> {
                List<Long> trend = new ArrayList<>(Collections.nCopies(nDays, 0L));
                return new BasicDBObject("policy", policy)
                        .append("misconfigured", misconfigured).append("skill", skill)
                        .append("count", 0L).append("ignored", 0L).append("trend", trend);
            });
            long count = AtlasGuardrailUtils.eventCount(e);
            row.put("count", row.getLong("count") + count);
            if (Status.IGNORED.name().equalsIgnoreCase(e.getStatus())) row.put("ignored", row.getLong("ignored") + count);
            Integer idx = dayIndex.get(e.getTimestamp() - e.getTimestamp() % Constants.ONE_DAY_TIMESTAMP);
            if (idx != null) {
                @SuppressWarnings("unchecked")
                List<Long> trend = (List<Long>) row.get("trend");
                trend.set(idx, trend.get(idx) + count);
            }
        }
        response.put("policies", new ArrayList<>(byPolicy.values()));
        return response;
    }

    public BasicDBObject buildKpis(InsightDataBundle bundle, String section) {
        if (section == null || section.isEmpty()) return buildKpis(bundle);
        BasicDBObject kpis = new BasicDBObject();
        if ("basic".equals(section)) {
            Pair<List<DashboardMaliciousEvent>, List<DashboardMaliciousEvent>> split = AtlasGuardrailUtils.splitByPeriod(bundle, false);
            List<DashboardMaliciousEvent> current = split == null ? null : split.getFirst();
            kpis.put("periodDays", AtlasGuardrailUtils.periodDays(bundle));
            kpis.put("managedDevices", bundle.deviceIdToUsername.size());
            kpis.put("openViolations", openViolations(current, split == null ? null : split.getSecond()));
            kpis.put("employeesInvolved", employeesInvolved(current, bundle));
        } else if ("cases".equals(section)) {
            List<DashboardMaliciousEvent> current = AtlasGuardrailUtils.currentCaseEvents(bundle);
            current = current == null ? null : AtlasGuardrailUtils.collapseConfigFindings(current);
            kpis.put("criticalUnassigned", criticalUnassigned(current));
            kpis.put("medianTriage", medianTriage(current));
        } else if ("behaviour".equals(section)) {
            List<DashboardMaliciousEvent> current = AtlasGuardrailUtils.currentPeriodEvents(bundle);
            kpis.put("blocked", blocked(current == null ? null : AtlasGuardrailUtils.collapseConfigFindings(current)));
        } else {
            throw new IllegalArgumentException("Unknown overview summary section");
        }
        return kpis;
    }

    public BasicDBObject buildKpis(InsightDataBundle bundle) {
        Pair<List<DashboardMaliciousEvent>, List<DashboardMaliciousEvent>> split = AtlasGuardrailUtils.splitByPeriod(bundle);
        List<DashboardMaliciousEvent> current = split == null ? null : split.getFirst();
        List<DashboardMaliciousEvent> previous = split == null ? null : split.getSecond();

        BasicDBObject kpis = new BasicDBObject();
        kpis.put("periodDays", AtlasGuardrailUtils.periodDays(bundle));
        kpis.put("managedDevices", bundle.deviceIdToUsername.size());
        kpis.put("openViolations", openViolations(current, previous));
        kpis.put("criticalUnassigned", criticalUnassigned(current));
        kpis.put("blocked", blocked(current));
        kpis.put("employeesInvolved", employeesInvolved(current, bundle));
        kpis.put("medianTriage", medianTriage(current));
        return kpis;
    }

    public BasicDBObject buildViolationsSources(InsightDataBundle bundle) {
        BasicDBObject response = new BasicDBObject();
        response.put("periodDays", AtlasGuardrailUtils.periodDays(bundle));
        Pair<List<DashboardMaliciousEvent>, List<DashboardMaliciousEvent>> split = AtlasGuardrailUtils.splitByPeriod(bundle, false);
        if (split == null) return response;
        int startTs = bundle.ctx.getStartTs();
        boolean hasPreviousPeriod = split.getSecond() != null;
        List<DashboardMaliciousEvent> events = new ArrayList<>(split.getFirst());
        if (hasPreviousPeriod) events.addAll(split.getSecond());

        Map<String, BasicDBObject> byType = new LinkedHashMap<>();
        for (String type : AtlasGuardrailUtils.ASSET_TYPES) byType.put(type, AtlasGuardrailUtils.assetTypeRow(type));

        Map<Integer, ApiCollection> collectionsById = new HashMap<>();
        for (ApiCollection c : bundle.collections) collectionsById.put(c.getId(), c);
        Map<String, String> remarksByServiceName = InsightUtil.remarksByServiceName(bundle.auditRows);
        Set<Integer> mcpServers = new HashSet<>();
        Set<String> mcpDevices = new HashSet<>();
        Set<Integer> unapprovedMcpServers = new HashSet<>();

        HostCollectionResolver resolver = bundle.hostResolver();
        Map<Integer, Map<String, Integer>> byCollection = resolver.countByCollection(events,
                e -> AtlasGuardrailUtils.isSkillFinding(e) ? null : AtlasGuardrailUtils.periodKey(e, startTs), AtlasGuardrailUtils::eventCount);
        for (Map.Entry<Integer, Map<String, Integer>> entry : byCollection.entrySet()) {
            ApiCollection c = collectionsById.get(entry.getKey());
            String type = c == null ? AtlasGuardrailUtils.ASSET_TYPE_OTHER : AgenticObserveUtil.getTypeFromCollection(c);
            String label = c == null ? null : AgenticObserveUtil.getPluginName(c);
            String host = c == null ? null : c.getHostName();
            int current = entry.getValue().getOrDefault(AtlasGuardrailUtils.PERIOD_CURRENT, 0);
            AtlasGuardrailUtils.addToAssetType(byType, type, label, host, current, entry.getValue().getOrDefault(AtlasGuardrailUtils.PERIOD_PREVIOUS, 0));
            if (AgenticObserveUtil.CLIENT_TYPE_MCP_SERVER.equals(type) && current > 0) {
                mcpServers.add(c.getId());
                String deviceId = InsightUtil.deviceIdOf(c);
                if (deviceId != null) mcpDevices.add(deviceId);
                if (!AtlasPeopleService.isSanctioned(c, bundle.allowlistNamesLower, remarksByServiceName)) unapprovedMcpServers.add(c.getId());
            }
        }
        for (DashboardMaliciousEvent e : events) {
            String period = AtlasGuardrailUtils.periodKey(e, startTs);
            boolean current = AtlasGuardrailUtils.PERIOD_CURRENT.equals(period);
            if (AtlasGuardrailUtils.isSkillFinding(e)) {
                AtlasGuardrailUtils.addToAssetType(byType, AgenticObserveUtil.CLIENT_TYPE_SKILL,
                        SkillEvaluationConcentrationProvider.extractSkillName(e.getUrl()), null, current ? AtlasGuardrailUtils.eventCount(e) : 0, current ? 0 : AtlasGuardrailUtils.eventCount(e));
            } else if (resolver.resolveEvent(e.getHost(), e.getActor()).isEmpty()) {
                AtlasGuardrailUtils.addToAssetType(byType, AtlasGuardrailUtils.ASSET_TYPE_OTHER, null, e.getHost(), current ? AtlasGuardrailUtils.eventCount(e) : 0, current ? 0 : AtlasGuardrailUtils.eventCount(e));
            }
        }

        BasicDBObject mcp = byType.get(AgenticObserveUtil.CLIENT_TYPE_MCP_SERVER);
        mcp.put("servers", mcpServers.size());
        mcp.put("devices", mcpDevices.size());
        mcp.put("unapproved", unapprovedMcpServers.size());
        List<BasicDBObject> assetTypes = new ArrayList<>();
        for (BasicDBObject row : byType.values()) {
            if (AtlasGuardrailUtils.ASSET_TYPE_OTHER.equals(row.getString("type")) && row.getLong("count") == 0) continue;
            assetTypes.add(AtlasGuardrailUtils.finishAssetTypeRow(row, hasPreviousPeriod));
        }
        response.put("assetTypes", assetTypes);
        return response;
    }

    public BasicDBObject buildTopAgenticAssets(InsightDataBundle bundle) {
        BasicDBObject response = new BasicDBObject();
        List<BasicDBObject> assets = new ArrayList<>();
        response.put("assets", assets);
        List<DashboardMaliciousEvent> events = AtlasGuardrailUtils.currentPeriodEvents(bundle, false);
        if (events == null) return response;
        events = AtlasGuardrailUtils.collapseConfigFindings(events);

        Map<String, TopAgenticAssetRow> skills = new LinkedHashMap<>();
        for (DashboardMaliciousEvent e : events) {
            String skill = SkillEvaluationConcentrationProvider.extractSkillName(e.getUrl());
            if (skill == null) continue;
            TopAgenticAssetRow row = skills.computeIfAbsent(skill, k -> new TopAgenticAssetRow(
                    AtlasAssetStatusService.toolKey(AtlasAssetStatusService.ROW_TYPE_SKILL, k), k, AgenticObserveUtil.CLIENT_TYPE_SKILL, null));
            row.addCount(AtlasGuardrailUtils.eventCount(e));
            row.addDevice(AgenticObserveUtil.extractEndpointId(e.getHost()), bundle);
        }

        AtlasAssetStatusService statusService = new AtlasAssetStatusService();
        Map<String, AtlasAssetStatus> decisions = new HashMap<>(statusService.loadDecisions());
        decisions.putAll(statusService.loadSkillDecisionsByName(skills.keySet()));

        Map<Integer, ApiCollection> collectionsById = new HashMap<>();
        for (ApiCollection c : bundle.collections) collectionsById.put(c.getId(), c);
        Map<Integer, Map<String, Integer>> byCollection = bundle.hostResolver().countByCollection(events,
                e -> AtlasGuardrailUtils.isSkillFinding(e) ? null : AtlasGuardrailUtils.PERIOD_CURRENT, AtlasGuardrailUtils::eventCount);

        Map<String, TopAgenticAssetRow> byAsset = new LinkedHashMap<>();
        for (Map.Entry<Integer, Map<String, Integer>> entry : byCollection.entrySet()) {
            ApiCollection c = collectionsById.get(entry.getKey());
            if (c == null) continue;
            String type = AgenticObserveUtil.getTypeFromCollection(c);
            if (!AtlasGuardrailUtils.AGENTIC_ASSET_TYPES.contains(type)) continue;
            AtlasToolRow asset = AtlasGuardrailUtils.collectionAsset(c, type);
            String key = AtlasGuardrailUtils.assetKey(c, type, asset);
            TopAgenticAssetRow row = byAsset.computeIfAbsent(key, k -> new TopAgenticAssetRow(k, asset == null ? c.getHostName() : asset.getName(), type, asset == null ? c.getHostName() : null));
            row.addCount(entry.getValue().getOrDefault(AtlasGuardrailUtils.PERIOD_CURRENT, 0));
            if (InsightUtil.isPersonalAccount(c)) row.markPersonal();
            row.addStatus(asset == null ? AtlasAssetStatus.UNAPPROVED : statusService.resolve(asset, decisions, bundle.allowlistNamesLower));
            row.addDevice(InsightUtil.deviceIdOf(c), bundle);
        }
        for (Map.Entry<String, TopAgenticAssetRow> entry : skills.entrySet()) {
            TopAgenticAssetRow row = entry.getValue();
            row.addStatus(statusService.resolve(AtlasGuardrailUtils.skillAsset(entry.getKey()), decisions, bundle.allowlistNamesLower));
            byAsset.put(row.key, row);
        }

        byAsset.values().stream()
                .sorted(Comparator.comparingInt((TopAgenticAssetRow row) -> AtlasGuardrailUtils.assetStatusPriority(row.status))
                        .thenComparing(Comparator.comparingLong((TopAgenticAssetRow row) -> row.count).reversed()))
                .limit(TOP_ROWS_LIMIT)
                .forEach(row -> assets.add(row.toResponse()));
        return response;
    }

    public BasicDBObject buildTopEmployees(InsightDataBundle bundle) {
        BasicDBObject response = new BasicDBObject();
        List<DashboardMaliciousEvent> events = AtlasGuardrailUtils.currentPeriodEvents(bundle, false);
        if (events == null) return response;

        Map<String, TopEmployeeRow> byEmployee = new HashMap<>();
        for (DashboardMaliciousEvent e : AtlasGuardrailUtils.collapseConfigFindings(events)) {
            String deviceId = AgenticObserveUtil.extractEndpointId(e.getHost());
            if (deviceId == null) continue;
            String username = bundle.usernameForDevice(deviceId);
            TopEmployeeRow row = byEmployee.computeIfAbsent(username != null ? username : deviceId,
                    k -> new TopEmployeeRow(k, AtlasGuardrailUtils.employeeTags(bundle, username)));
            row.addViolation(deviceId, e.getHost(), AtlasGuardrailUtils.isCritical(e), AtlasGuardrailUtils.eventCount(e));
        }

        response.put("employees", byEmployee.values().stream()
                .sorted(Comparator.comparingLong((TopEmployeeRow row) -> row.critical).thenComparingLong(row -> row.count).reversed())
                .limit(TOP_ROWS_LIMIT)
                .map(TopEmployeeRow::toResponse)
                .collect(Collectors.toList()));
        return response;
    }

    public BasicDBObject buildAttention(InsightDataBundle bundle) {
        List<BasicDBObject> rows = new ArrayList<>();
        for (InsightProvider provider : ATTENTION_PROVIDERS) {
            InsightResult r = provider.compute(bundle, bundle.ctx, InsightProvider.Scope.LIST);
            if (isAttentionReady(r)) rows.add(attentionRow(r));
        }
        for (InsightProvider provider : DETAIL_ATTENTION_PROVIDERS) {
            InsightResult r = provider.compute(bundle, bundle.ctx, InsightProvider.Scope.DETAIL);
            BasicDBObject row = isAttentionReady(r) ? detailAttentionRow(r, bundle) : null;
            if (row != null) rows.add(row);
        }
        BasicDBObject response = new BasicDBObject();
        response.put("rows", rows.stream()
                .sorted(Comparator.comparingInt(row -> InsightUtil.severityRank(row.getString("severity"))))
                .limit(ATTENTION_ROWS_LIMIT)
                .collect(Collectors.toList()));
        return response;
    }

    private static BasicDBObject openViolations(List<DashboardMaliciousEvent> current, List<DashboardMaliciousEvent> previous) {
        BasicDBObject kpi = new BasicDBObject();
        if (current == null) return kpi;
        kpi.put("count", current.stream().filter(AtlasGuardrailUtils::isOpen).mapToLong(AtlasGuardrailUtils::eventCount).sum());
        if (previous != null) {
            kpi.put("change", AtlasGuardrailUtils.eventCount(current) - AtlasGuardrailUtils.eventCount(previous));
        }
        return kpi;
    }

    private static BasicDBObject criticalUnassigned(List<DashboardMaliciousEvent> current) {
        BasicDBObject kpi = new BasicDBObject();
        if (current == null) return kpi;
        List<DashboardMaliciousEvent> matching = current.stream()
                .filter(AtlasGuardrailUtils::isOpenCriticalUnassigned)
                .collect(Collectors.toList());
        kpi.put("count", AtlasGuardrailUtils.eventCount(matching));
        matching.stream().mapToLong(DashboardMaliciousEvent::getTimestamp).min()
                .ifPresent(oldest -> kpi.put("oldestAgeSeconds", Math.max(0, Context.now() - oldest)));
        return kpi;
    }

    private static BasicDBObject blocked(List<DashboardMaliciousEvent> current) {
        BasicDBObject kpi = new BasicDBObject();
        if (current == null) return kpi;
        long blocked = current.stream().filter(e -> AtlasGuardrailUtils.BEHAVIOUR_BLOCK.equalsIgnoreCase(e.getBehaviour())).mapToLong(AtlasGuardrailUtils::eventCount).sum();
        kpi.put("count", blocked);
        if (!current.isEmpty()) {
            kpi.put("sharePct", Math.round(blocked * 100.0 / AtlasGuardrailUtils.eventCount(current)));
        }
        return kpi;
    }

    private static BasicDBObject employeesInvolved(List<DashboardMaliciousEvent> current, InsightDataBundle bundle) {
        BasicDBObject kpi = new BasicDBObject();
        if (current == null) return kpi;
        Set<String> devices = new HashSet<>();
        Set<String> users = new HashSet<>();
        for (DashboardMaliciousEvent e : current) {
            String deviceId = AgenticObserveUtil.extractEndpointId(e.getHost());
            if (deviceId == null) continue;
            devices.add(deviceId);
            String username = bundle.usernameForDevice(deviceId);
            users.add(username != null ? username : deviceId);
        }
        kpi.put("count", users.size());
        kpi.put("devices", devices.size());
        return kpi;
    }

    private static BasicDBObject medianTriage(List<DashboardMaliciousEvent> current) {
        BasicDBObject kpi = new BasicDBObject();
        kpi.put("targetHours", AtlasGuardrailUtils.TRIAGE_TARGET_HOURS);
        if (current == null) return kpi;
        Map<Long, Long> waits = new TreeMap<>();
        long count = 0;
        for (DashboardMaliciousEvent e : current) {
            if (e.getFirstTriagedAt() > 0 && e.getFirstTriagedAt() >= e.getTimestamp()) {
                long occurrences = AtlasGuardrailUtils.eventCount(e);
                waits.merge(e.getFirstTriagedAt() - e.getTimestamp(), occurrences, Long::sum);
                count += occurrences;
            }
        }
        if (count > 0) {
            long lower = (count - 1) / 2;
            long upper = count / 2;
            long seen = 0;
            Long first = null;
            for (Map.Entry<Long, Long> entry : waits.entrySet()) {
                seen += entry.getValue();
                if (first == null && seen > lower) first = entry.getKey();
                if (seen > upper) {
                    kpi.put("seconds", Math.round(first / 2.0 + entry.getKey() / 2.0));
                    break;
                }
            }
        }
        return kpi;
    }

    private static long metricValue(InsightResult r, String key) {
        for (InsightResult.Metric m : r.getMetrics()) {
            if (key.equals(m.getKey()) && m.getValue() != null) return m.getValue().longValue();
        }
        return 0;
    }

    private static BasicDBObject attentionRow(InsightResult r) {
        List<BasicDBObject> ctas = new ArrayList<>();
        for (InsightResult.Cta cta : r.getCtas()) {
            ctas.add(new BasicDBObject("id", cta.getId()).append("label", cta.getLabel()).append("route", cta.getRoute())
                    .append("params", cta.getParams()).append("primary", cta.isPrimary()));
        }
        return new BasicDBObject("id", r.getInsightId()).append("severity", r.getSeverity()).append("title", r.getTitle())
                .append("meta", r.getHeadline()).append("count", metricValue(r, AtlasGuardrailUtils.METRIC_VIOLATIONS))
                .append("ctas", ctas);
    }

    private static boolean isAttentionReady(InsightResult r) {
        return InsightResult.Status.READY.name().equals(r.getStatus()) && r.getSeverity() != null;
    }

    private static BasicDBObject detailAttentionRow(InsightResult r, InsightDataBundle bundle) {
        if (r.getCtas() == null || r.getCtas().isEmpty() || r.getEvidence() == null || r.getEvidence().isEmpty()) return null;
        List<Map<String, Object>> evidence = r.getEvidence().get(0).getRows();
        if (evidence == null || evidence.isEmpty()) return null;

        String user;
        String policy = null;
        String meta;
        if (InsightId.ALERT_FATIGUE.name().equals(r.getInsightId())) {
            Map<String, Object> params = r.getCtas().stream().map(InsightResult.Cta::getParams)
                    .filter(p -> p != null && p.get("user") != null).findFirst().orElse(null);
            if (params == null) return null;
            user = String.valueOf(params.get("user"));
            policy = String.valueOf(params.get("policy"));
            String displayUser = bundle.deviceIdToUsername == null ? user : bundle.deviceIdToUsername.getOrDefault(user, user);
            String policyName = policy;
            Map<String, Object> incident = evidence.stream()
                    .filter(row -> policyName.equals(row.get("Policy")) && displayUser.equals(row.get("User")))
                    .max(Comparator.comparingInt(row -> Integer.parseInt(String.valueOf(row.get("Max in 24h")))))
                    .orElse(null);
            if (incident == null) return null;
            meta = displayUser + " · " + policy + " · " + incident.get("Evidence type") + " · "
                    + InsightUtil.grouped(Long.parseLong(String.valueOf(incident.get("Max in 24h")))) + " in 24h";
        } else if (InsightId.PROMPT_INJECTION_REPEATS.name().equals(r.getInsightId())) {
            Map<String, Object> params = r.getCtas().get(0).getParams();
            if (params == null || params.get("user") == null) return null;
            user = String.valueOf(params.get("user"));
            policy = String.valueOf(params.get("policy"));
            Map<String, Object> repeat = evidence.get(0);
            meta = repeat.get("Source") + " · " + policy + " · " + repeat.get("Count") + " with the same phrase";
        } else if (InsightId.CREDENTIAL_EXPOSURE.name().equals(r.getInsightId())) {
            Map<String, Object> match = evidence.get(0);
            user = String.valueOf(match.get("User"));
            meta = user + " · " + match.get("Pattern type") + " · labeled as " + match.get("Currently labeled as");
        } else {
            return null;
        }

        Map<String, Object> review = new HashMap<>();
        if (policy != null) review.put("latestAttack", policy);
        if (!UNATTRIBUTED_ACTOR.equals(user)) review.put("actor", user);
        BasicDBObject cta = new BasicDBObject("id", "review_violations").append("label", "Review")
                .append("route", InsightRoutes.THREAT_ACTIVITY).append("params", review).append("primary", true);
        return new BasicDBObject("id", r.getInsightId()).append("severity", r.getSeverity()).append("title", r.getTitle())
                .append("meta", meta).append("count", null).append("ctas", Collections.singletonList(cta));
    }

    private static class TopAgenticAssetRow {
        private final String key;
        private final String name;
        private final String type;
        private final String host;
        private final Set<String> devices = new HashSet<>();
        private final Set<String> people = new HashSet<>();
        private long count;
        private boolean personal;
        private String status;

        private TopAgenticAssetRow(String key, String name, String type, String host) {
            this.key = key;
            this.name = name;
            this.type = type;
            this.host = host;
        }

        private void addCount(long violations) {
            count += violations;
        }

        private void markPersonal() {
            personal = true;
        }

        private void addStatus(AtlasAssetStatus candidate) {
            String candidateName = AtlasAssetStatus.nameOf(candidate);
            if (status == null || AtlasGuardrailUtils.assetStatusPriority(candidateName) < AtlasGuardrailUtils.assetStatusPriority(status)) {
                status = candidateName;
            }
        }

        private void addDevice(String deviceId, InsightDataBundle bundle) {
            if (deviceId == null) return;
            devices.add(deviceId);
            String username = bundle.usernameForDevice(deviceId);
            people.add(username != null ? username : deviceId);
        }

        private BasicDBObject toResponse() {
            return new BasicDBObject("key", key).append("name", name).append("type", type).append("count", count)
                    .append("personal", personal).append("status", status)
                    .append("devices", devices.size()).append("people", people.size()).append("host", host);
        }
    }

    private static class TopEmployeeRow {
        private final String name;
        private final List<String> tags;
        private final Set<String> devices = new HashSet<>();
        private final Set<String> hosts = new HashSet<>();
        private long count;
        private long critical;

        private TopEmployeeRow(String name, List<String> tags) {
            this.name = name;
            this.tags = tags;
        }

        private void addViolation(String deviceId, String host, boolean isCritical, int occurrences) {
            count += occurrences;
            if (isCritical) critical += occurrences;
            devices.add(deviceId);
            hosts.add(host);
        }

        private BasicDBObject toResponse() {
            return new BasicDBObject("name", name).append("tags", tags).append("count", count)
                    .append("critical", critical).append("devices", devices.size()).append("hosts", hosts);
        }
    }
}
