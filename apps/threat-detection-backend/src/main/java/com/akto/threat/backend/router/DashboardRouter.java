package com.akto.threat.backend.router;

import com.akto.threat.backend.utils.ThreatUtils;

import com.akto.ProtoMessageUtils;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.DailyActorsCountRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchAlertFiltersRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchMaliciousEventsRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatConfiguration;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListGuardrailViolationPayloadsRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListMaliciousRequestsRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListThreatActorsRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListThreatApiRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ModifyThreatActorStatusRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.BulkModifyThreatActorStatusRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.SplunkIntegrationRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatActivityTimelineRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatActorByCountryRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatActorFilterRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatCategoryWiseCountRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatSeverityWiseCountRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.UpdateMaliciousEventStatusRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.UpdateMaliciousEventStatusResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.DeleteMaliciousEventsRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.DeleteMaliciousEventsResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchThreatsForActorRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchTopNDataRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchHostSeverityCountsRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.GuardrailOverviewRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchSkillSeverityCountsRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchDashboardTopDataRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ToggleArchivalEnabledRequest;
import com.akto.threat.backend.dao.MaliciousEventDao;
import com.akto.threat.backend.dao.GuardrailSkippedCheckDao;
import com.akto.threat.backend.service.GuardrailOverviewService;
import com.akto.threat.backend.service.GuardrailSkippedCheckService;
import com.akto.threat.backend.service.MaliciousEventService;
import com.akto.threat.backend.service.ThreatActorService;
import com.akto.threat.backend.service.ThreatApiService;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.google.protobuf.Message;
import org.bson.Document;
import org.bson.json.JsonMode;
import org.bson.json.JsonWriterSettings;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import com.akto.threat.backend.tasks.ElasticForwarder;
import com.akto.threat.backend.tasks.QRadarForwarder;
import com.akto.threat.backend.tasks.SentinelForwarder;
import io.vertx.ext.web.RequestBody;
import io.vertx.ext.web.Router;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.Optional;
import org.apache.commons.lang3.StringUtils;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;

public class DashboardRouter implements ARouter {

    private static final LoggerMaker logger = new LoggerMaker(DashboardRouter.class, LogDb.THREAT_DETECTION);

    private final MaliciousEventService dsService;
    private final ThreatActorService threatActorService;
    private final ThreatApiService threatApiService;
    private final GuardrailOverviewService guardrailOverviewService;
    private final GuardrailSkippedCheckService skippedCheckService =
        new GuardrailSkippedCheckService(GuardrailSkippedCheckDao.instance);

    public DashboardRouter(
        MaliciousEventService dsService,
        ThreatActorService threatActorService,
        ThreatApiService threatApiService
    ) {
        this.dsService = dsService;
        this.threatActorService = threatActorService;
        this.threatApiService = threatApiService;
        this.guardrailOverviewService = new GuardrailOverviewService(MaliciousEventDao.instance, dsService);
    }

    /** http(s):// for an HTTP Receiver; tcp://host:port or tls://host:port for a TCP or TLS Syslog log source. */
    private static boolean isQRadarUrl(String url) {
        return url != null && (url.matches("(?i)^https?://\\S+$") || url.matches("(?i)^(tcp|tls)://[^\\s:/]+:\\d+/?$"));
    }

    private static Document sentinelRequest(io.vertx.ext.web.RoutingContext ctx) {
        String body = ctx.body().asString();
        return body == null || body.isEmpty() ? new Document() : Document.parse(body);
    }

    private static Long longHeader(io.vertx.ext.web.RoutingContext ctx, String name) {
        try {
            return Long.parseLong(Optional.ofNullable(ctx.request().getHeader(name)).orElse("0"));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String getContextSourceHeader(io.vertx.ext.web.RoutingContext ctx) {
        return StringUtils.defaultIfBlank(
            ctx.request().getHeader("x-context-source"),
            CONTEXT_SOURCE.API.name()
        );
    }

    private Map<String, Object> convertProtoFilterToMap(ListMaliciousRequestsRequest.Filter protoFilter) {
        Map<String, Object> filterMap = new HashMap<>();

        if (!protoFilter.getActorsList().isEmpty()) {
            filterMap.put("ips", new ArrayList<>(protoFilter.getActorsList()));
        }
        if (!protoFilter.getUrlsList().isEmpty()) {
            filterMap.put("urls", new ArrayList<>(protoFilter.getUrlsList()));
        }
        if (!protoFilter.getTypesList().isEmpty()) {
            filterMap.put("types", new ArrayList<>(protoFilter.getTypesList()));
        }
        if (!protoFilter.getLatestAttackList().isEmpty()) {
            filterMap.put("latestAttack", new ArrayList<>(protoFilter.getLatestAttackList()));
        }
        if (!protoFilter.getHostsList().isEmpty()) {
            filterMap.put("hosts", new ArrayList<>(protoFilter.getHostsList()));
        }
        if (protoFilter.hasStatusFilter()) {
            filterMap.put("statusFilter", protoFilter.getStatusFilter());
        }
        if (protoFilter.hasDetectedAtTimeRange()) {
            Map<String, Integer> timeRange = new HashMap<>();
            if (protoFilter.getDetectedAtTimeRange().hasStart()) {
                timeRange.put("start", (int) protoFilter.getDetectedAtTimeRange().getStart());
            }
            if (protoFilter.getDetectedAtTimeRange().hasEnd()) {
                timeRange.put("end", (int) protoFilter.getDetectedAtTimeRange().getEnd());
            }
            filterMap.put("detected_at_time_range", timeRange);
        }

        if (protoFilter.hasLatestApiOrigRegex() && !protoFilter.getLatestApiOrigRegex().isEmpty()) {
            filterMap.put("latestApiOrigRegex", protoFilter.getLatestApiOrigRegex());
        }
        if (!protoFilter.getCaseOwnersList().isEmpty()) {
            filterMap.put("caseOwners", new ArrayList<>(protoFilter.getCaseOwnersList()));
        }
        if (protoFilter.hasHasCaseNotes()) {
            filterMap.put("hasCaseNotes", protoFilter.getHasCaseNotes());
        }

        return filterMap;
    }

    // One Guardrail overview panel: parses the shared request and answers with whatever the panel returns.
    @FunctionalInterface
    private interface OverviewPanel {
        Message fetch(String accountId, GuardrailOverviewRequest request, String contextSource, Document hostScopeMatch);
    }

    private void overviewRoute(Router router, String path, OverviewPanel panel) {
        router
            .post(path)
            .blockingHandler(ctx -> {
                GuardrailOverviewRequest req = ProtoMessageUtils.<
                GuardrailOverviewRequest
                >toProtoMessage(
                    GuardrailOverviewRequest.class,
                    ctx.body().asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    panel.fetch(
                        ctx.get("accountId"),
                        req,
                        getContextSourceHeader(ctx),
                        req.hasHostScope() ? ThreatUtils.hostScopeMatch(req.getHostScope()) : null
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            }, false);
    }

    @Override
    public Router setup(Vertx vertx) {
        Router router = Router.router(vertx);

        router.route().handler(ctx -> {
            long start = System.currentTimeMillis();
            String path = ctx.request().path();
            ctx.response().endHandler(v ->
                logger.info("api=" + path + " status=" + ctx.response().getStatusCode()
                    + " duration=" + (System.currentTimeMillis() - start) + "ms")
            );
            ctx.next();
        });

        router
            .post("/fetch_filters")
            .blockingHandler(ctx -> {
                RequestBody reqBody = ctx.body();
                FetchAlertFiltersRequest req = ProtoMessageUtils.<
                    FetchAlertFiltersRequest
                >toProtoMessage(
                    FetchAlertFiltersRequest.class,
                    reqBody.asString()
                ).orElse(FetchAlertFiltersRequest.newBuilder().build());

                String contextSource = getContextSourceHeader(ctx);
                ProtoMessageUtils.toString(
                    dsService.fetchAlertFilters(
                        ctx.get("accountId"),
                        req,
                        contextSource
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            }, false);

        router
            .post("/backfill_activity_group_keys")
            .blockingHandler(ctx -> {
                int updated = dsService.backfillActivityGroupKeys(ctx.get("accountId"));
                ctx.response().setStatusCode(200).end("{\"updated\": " + updated + "}");
            });

        router
            .post("/list_malicious_requests")
            .blockingHandler(ctx -> {
                String contextSource = getContextSourceHeader(ctx);
                // Skills Evaluations / Misconfigured Settings partition modes ("only" | "exclude"),
                // Atlas-only. Passed as headers like x-context-source so we don't need new proto
                // filter fields.
                String skillEvalMode = ctx.request().getHeader("x-skill-eval-mode");
                String configEvalMode = ctx.request().getHeader("x-config-eval-mode");
                String humanResponseFilter = ctx.request().getHeader("x-human-response");

                RequestBody reqBody = ctx.body();
                ListMaliciousRequestsRequest req = ProtoMessageUtils.<
                    ListMaliciousRequestsRequest
                >toProtoMessage(
                    ListMaliciousRequestsRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    dsService.listMaliciousRequests(ctx.get("accountId"), req, contextSource, skillEvalMode, configEvalMode, humanResponseFilter, ctx.request().getHeader("x-event-ref-id"), ctx.request().getHeader("x-event-trace-id"))
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            }, false);

        router
            .post("/list_guardrail_violation_payloads")
            .blockingHandler(ctx -> {
                String contextSource = getContextSourceHeader(ctx);

                RequestBody reqBody = ctx.body();
                ListGuardrailViolationPayloadsRequest req = ProtoMessageUtils.<
                    ListGuardrailViolationPayloadsRequest
                >toProtoMessage(
                    ListGuardrailViolationPayloadsRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    dsService.listGuardrailViolationPayloads(ctx.get("accountId"), req, contextSource)
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            });

        router
                .post("/delete_all_malicious_events")
                .blockingHandler(ctx -> {
                    threatActorService.deleteAllMaliciousEvents(
                        ctx.get("accountId")
                    );
                    ctx.response().setStatusCode(200).end();
                });

        router
            .post("/list_threat_actors")
            .blockingHandler(ctx -> {
                String contextSource = getContextSourceHeader(ctx);

                RequestBody reqBody = ctx.body();
                ListThreatActorsRequest req = ProtoMessageUtils.<
                    ListThreatActorsRequest
                >toProtoMessage(
                    ListThreatActorsRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatActorService.listThreatActors(
                        ctx.get("accountId"),
                        req,
                        contextSource
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            }, false);

        router
            .post("/list_threat_apis")
            .blockingHandler(ctx -> {
                String contextSource = getContextSourceHeader(ctx);

                RequestBody reqBody = ctx.body();
                ListThreatApiRequest req = ProtoMessageUtils.<
                    ListThreatApiRequest
                >toProtoMessage(
                    ListThreatApiRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatApiService.listThreatApis(ctx.get("accountId"), req, contextSource)
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            });

        router
            .post("/get_actors_count_per_country")
            .blockingHandler(ctx -> {
                String contextSource = getContextSourceHeader(ctx);

                RequestBody reqBody = ctx.body();
                ThreatActorByCountryRequest req = ProtoMessageUtils.<
                    ThreatActorByCountryRequest
                >toProtoMessage(
                    ThreatActorByCountryRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatActorService.getThreatActorByCountry(
                        ctx.get("accountId"),
                        req,
                        contextSource
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            }, false);

        router
            .get("/get_threat_configuration")
            .blockingHandler(ctx -> {
                ProtoMessageUtils.toString(
                    threatActorService.fetchThreatConfiguration(
                        ctx.get("accountId")
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            });

        router
            .post("/modify_threat_configuration")
            .blockingHandler(ctx -> {
                RequestBody reqBody = ctx.body();
                ThreatConfiguration req = ProtoMessageUtils.<
                    ThreatConfiguration
                >toProtoMessage(
                    ThreatConfiguration.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }
                ProtoMessageUtils.toString(
                    threatActorService.modifyThreatConfiguration(
                        ctx.get("accountId"),
                        req
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            });

        router
            .post("/toggle_archival_enabled")
            .blockingHandler(ctx -> {
                RequestBody reqBody = ctx.body();
                ToggleArchivalEnabledRequest req = ProtoMessageUtils.<
                    ToggleArchivalEnabledRequest
                >toProtoMessage(
                    ToggleArchivalEnabledRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }
                ProtoMessageUtils.toString(
                    threatActorService.toggleArchivalEnabled(
                        ctx.get("accountId"),
                        req
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            });

        router
            .get("/fetch_filters_for_threat_actors")
            .blockingHandler(ctx -> {
                ProtoMessageUtils.toString(
                    dsService.fetchThreatActorFilters(
                        ctx.get("accountId"),
                        ThreatActorFilterRequest.newBuilder().build()
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            }, false);

        router
        .post("/get_subcategory_wise_count")
            .blockingHandler(ctx -> {
                String contextSource = getContextSourceHeader(ctx);

                RequestBody reqBody = ctx.body();
                ThreatCategoryWiseCountRequest req = ProtoMessageUtils.<
                    ThreatCategoryWiseCountRequest
                >toProtoMessage(
                    ThreatCategoryWiseCountRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatApiService.getSubCategoryWiseCount(
                        ctx.get("accountId"),
                        req,
                        contextSource
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            }, false);

        // Counts by event type (Tool, Skill, Resource, Prompt, Config); same request as /get_subcategory_wise_count.
        router
        .post("/get_type_wise_count")
            .blockingHandler(ctx -> {
                String contextSource = getContextSourceHeader(ctx);

                RequestBody reqBody = ctx.body();
                ThreatCategoryWiseCountRequest req = ProtoMessageUtils.<
                    ThreatCategoryWiseCountRequest
                >toProtoMessage(
                    ThreatCategoryWiseCountRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatApiService.getTypeWiseCount(
                        ctx.get("accountId"),
                        req,
                        contextSource,
                        ctx.request().getHeader("x-skill-eval-mode"),
                        ctx.request().getHeader("x-config-eval-mode")
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            }, false);

            router
            .post("/get_severity_wise_count")
            .blockingHandler(ctx -> {
                String contextSource = getContextSourceHeader(ctx);

                RequestBody reqBody = ctx.body();
                ThreatSeverityWiseCountRequest req = ProtoMessageUtils.<
                    ThreatSeverityWiseCountRequest
                >toProtoMessage(
                    ThreatSeverityWiseCountRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatApiService.getSeverityWiseCount(
                        ctx.get("accountId"),
                        req,
                        contextSource,
                        ctx.request().getHeader("x-skill-eval-mode"),
                        ctx.request().getHeader("x-config-eval-mode")
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            }, false);

        router
            .post("/fetchAggregateMaliciousRequests")
            .blockingHandler(ctx -> {
                RequestBody reqBody = ctx.body();
                FetchMaliciousEventsRequest req = ProtoMessageUtils.<
                FetchMaliciousEventsRequest
                >toProtoMessage(
                    FetchMaliciousEventsRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatActorService.fetchAggregateMaliciousRequests(
                        ctx.get("accountId"),
                        req
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            });
        
        router
            .post("/fetchQRadarIntegration")
            .blockingHandler(ctx -> ctx.response().setStatusCode(200)
                .end(QRadarForwarder.fetchConfig(ctx.get("accountId")).toJson()));

        router
            .post("/saveQRadarIntegration")
            .blockingHandler(ctx -> {
                JsonObject req = ctx.body().asJsonObject();
                String url = req == null ? null : req.getString("url");
                if (!isQRadarUrl(url)) {
                    ctx.response().setStatusCode(400).end(new JsonObject().put("errorMessage", "A valid http(s)://, tcp://host:port or tls://host:port URL is required").encode());
                    return;
                }
                QRadarForwarder.saveConfig(ctx.get("accountId"), url, req.getString("authToken"), req.getBoolean("enabled", false));
                ctx.response().setStatusCode(200).end("{}");
            });

        router
            .post("/testQRadarIntegration")
            .blockingHandler(ctx -> {
                JsonObject req = ctx.body().asJsonObject();
                String url = req == null ? null : req.getString("url");
                if (!isQRadarUrl(url)) {
                    ctx.response().setStatusCode(400).end(new JsonObject().put("errorMessage", "A valid http(s)://, tcp://host:port or tls://host:port URL is required").encode());
                    return;
                }
                String error = QRadarForwarder.sendTestEvent(ctx.get("accountId"), url, req.getString("authToken"));
                ctx.response().setStatusCode(200).end(new JsonObject().put("error", error).encode());
            });

        router
            .post("/fetchElasticIntegration")
            .blockingHandler(ctx -> ctx.response().setStatusCode(200)
                .end(ElasticForwarder.fetchConfig(ctx.get("accountId")).toJson()));

        router
            .post("/saveElasticIntegration")
            .blockingHandler(ctx -> {
                JsonObject req = Optional.ofNullable(ctx.body().asJsonObject()).orElseGet(JsonObject::new);
                String error = ElasticForwarder.saveConfig(ctx.get("accountId"), req.getString("url"),
                    req.getString("apiKey"), req.getString("dataStream"), req.getBoolean("enabled"));
                if (error != null) {
                    ctx.response().setStatusCode(400).end(new JsonObject().put("errorMessage", error).encode());
                    return;
                }
                ctx.response().setStatusCode(200).end("{}");
            });

        router
            .post("/testElasticIntegration")
            .blockingHandler(ctx -> {
                JsonObject req = Optional.ofNullable(ctx.body().asJsonObject()).orElseGet(JsonObject::new);
                String error = ElasticForwarder.sendTestEvent(ctx.get("accountId"), req.getString("url"),
                    req.getString("apiKey"), req.getString("dataStream"));
                ctx.response().setStatusCode(200).end(new JsonObject().put("error", error).encode());
            });

        router
            .post("/fetchSentinelIntegration")
            .blockingHandler(ctx -> ctx.response().setStatusCode(200)
                .end(SentinelForwarder.fetchConfig(ctx.get("accountId")).toJson()));

        router
            .post("/saveSentinelIntegration")
            .blockingHandler(ctx -> {
                Document req = sentinelRequest(ctx);
                if (req.containsKey("toggleStream")) {
                    String error = SentinelForwarder.toggleStream(ctx.get("accountId"), req.getString("toggleStream"),
                        Boolean.TRUE.equals(req.get("enabled")));
                    if (error != null) {
                        ctx.response().setStatusCode(400).end(new JsonObject().put("errorMessage", error).encode());
                        return;
                    }
                    ctx.response().setStatusCode(200)
                        .end(SentinelForwarder.fetchConfig(ctx.get("accountId")).toJson());
                    return;
                }
                String invalid = SentinelForwarder.validate(ctx.get("accountId"), req);
                if (invalid != null) {
                    ctx.response().setStatusCode(400).end(new JsonObject().put("errorMessage", invalid).encode());
                    return;
                }
                Document saved = SentinelForwarder.saveConfig(ctx.get("accountId"), req,
                    Boolean.TRUE.equals(req.getBoolean("enabled")));
                if (saved == null) {
                    ctx.response().setStatusCode(409).end(new JsonObject()
                        .put("errorMessage", "Stream settings changed. Refresh and try again.").encode());
                    return;
                }
                ctx.response().setStatusCode(200).end(saved.toJson());
            });

        router
            .post("/testSentinelIntegration")
            .blockingHandler(ctx -> {
                Document req = sentinelRequest(ctx);
                String invalid = SentinelForwarder.validate(ctx.get("accountId"), req);
                if (invalid != null) {
                    ctx.response().setStatusCode(400).end(new JsonObject().put("errorMessage", invalid).encode());
                    return;
                }
                String error = SentinelForwarder.sendTestEvent(ctx.get("accountId"), req);
                ctx.response().setStatusCode(200).end(new JsonObject().put("error", error).encode());
            });

        router
            .post("/addSplunkIntegration")
            .blockingHandler(ctx -> {
                RequestBody reqBody = ctx.body();
                SplunkIntegrationRequest req = ProtoMessageUtils.<
                SplunkIntegrationRequest
                >toProtoMessage(
                    SplunkIntegrationRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatActorService.addSplunkIntegration(
                        ctx.get("accountId"),
                        req
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            });

        router
            .post("/modifyThreatActorStatus")
            .blockingHandler(ctx -> {
                RequestBody reqBody = ctx.body();
                ModifyThreatActorStatusRequest req = ProtoMessageUtils.<
                ModifyThreatActorStatusRequest
                >toProtoMessage(
                    ModifyThreatActorStatusRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatActorService.modifyThreatActorStatus(
                        ctx.get("accountId"),
                        req
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            });

        router
            .post("/bulkModifyThreatActorStatus")
            .blockingHandler(ctx -> {
                RequestBody reqBody = ctx.body();
                BulkModifyThreatActorStatusRequest req = ProtoMessageUtils.<
                BulkModifyThreatActorStatusRequest
                >toProtoMessage(
                    BulkModifyThreatActorStatusRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatActorService.bulkModifyThreatActorStatus(
                        ctx.get("accountId"),
                        req
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            });

        router
            .post("/get_daily_actor_count")
            .blockingHandler(ctx -> {
                String contextSource = getContextSourceHeader(ctx);

                RequestBody reqBody = ctx.body();
                DailyActorsCountRequest req = ProtoMessageUtils.<
                DailyActorsCountRequest
                >toProtoMessage(
                    DailyActorsCountRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatActorService.getDailyActorCounts(
                        ctx.get("accountId"),
                        req.getStartTs(),
                        req.getEndTs(),
                        req.getLatestAttackList(),
                        contextSource,
                        req.hasHostScope() ? ThreatUtils.hostScopeMatch(req.getHostScope()) : null
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            }, false);
        
        router
            .post("/get_threat_activity_timeline")
            .blockingHandler(ctx -> {
                String contextSource = getContextSourceHeader(ctx);

                RequestBody reqBody = ctx.body();
                ThreatActivityTimelineRequest req = ProtoMessageUtils.<
                ThreatActivityTimelineRequest
                >toProtoMessage(
                    ThreatActivityTimelineRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatActorService.getThreatActivityTimeline(
                        ctx.get("accountId"),
                        req.getStartTs(),
                        req.getEndTs(),
                        req.getLatestAttackList(),
                        contextSource,
                        req.hasHostScope() ? ThreatUtils.hostScopeMatch(req.getHostScope()) : null
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            }, false);

        router
            .post("/update_malicious_event_status")
            .blockingHandler(ctx -> {
                RequestBody reqBody = ctx.body();
                String contextSource = getContextSourceHeader(ctx);

                UpdateMaliciousEventStatusRequest req = ProtoMessageUtils.<
                    UpdateMaliciousEventStatusRequest
                >toProtoMessage(
                    UpdateMaliciousEventStatusRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                // Determine which type of update to perform
                List<String> eventIds = null;
                Map<String, Object> filterMap = null;
                if (req.hasEventId()) {
                    // Single event update
                    eventIds = java.util.Arrays.asList(req.getEventId());
                } else if (!req.getEventIdsList().isEmpty()) {
                    // Bulk update by IDs
                    eventIds = req.getEventIdsList();
                } else if (req.hasFilter()) {
                    // Filtered update - convert proto filter to Map
                    filterMap = convertProtoFilterToMap(req.getFilter());
                } else {
                    ctx.response().setStatusCode(400).end("Must provide event_id, event_ids, or filter");
                    return;
                }

                int updatedCount = dsService.updateMaliciousEventStatus(
                    ctx.get("accountId"),
                    eventIds,
                    filterMap,
                    req.getStatus(),
                    req.getJiraTicketUrl(),
                    contextSource,
                    req.hasHumanResponse() ? req.getHumanResponse() : null,
                    req.hasCaseOwner() ? req.getCaseOwner() : null,
                    req.hasCaseNotes() ? req.getCaseNotes() : null,
                    req.hasUpdatedBy() ? req.getUpdatedBy() : null
                );

                UpdateMaliciousEventStatusResponse resp = UpdateMaliciousEventStatusResponse.newBuilder()
                    .setSuccess(updatedCount > 0)
                    .setMessage(updatedCount > 0 ?
                        String.format("Successfully updated %d event(s)", updatedCount) :
                        "No events updated")
                    .setUpdatedCount(updatedCount)
                    .build();

                ProtoMessageUtils.toString(resp)
                    .ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            });

        router
            .post("/delete_malicious_events")
            .blockingHandler(ctx -> {
                RequestBody reqBody = ctx.body();
                String contextSource = getContextSourceHeader(ctx);

                DeleteMaliciousEventsRequest req = ProtoMessageUtils.<
                    DeleteMaliciousEventsRequest
                >toProtoMessage(
                    DeleteMaliciousEventsRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                // Determine which type of delete to perform
                List<String> eventIds = null;
                Map<String, Object> filterMap = null;

                if (!req.getEventIdsList().isEmpty()) {
                    // Delete by IDs
                    eventIds = req.getEventIdsList();
                } else if (req.hasFilter()) {
                    // Filtered delete - convert proto filter to Map
                    filterMap = convertProtoFilterToMap(req.getFilter());
                } else {
                    ctx.response().setStatusCode(400).end("Must provide event_ids or filter");
                    return;
                }

                int deletedCount = dsService.deleteMaliciousEvents(
                    ctx.get("accountId"),
                    eventIds,
                    filterMap,
                    contextSource
                );

                DeleteMaliciousEventsResponse resp = DeleteMaliciousEventsResponse.newBuilder()
                    .setSuccess(deletedCount > 0)
                    .setMessage(deletedCount > 0 ?
                        String.format("Successfully deleted %d event(s)", deletedCount) :
                        "No events deleted")
                    .setDeletedCount(deletedCount)
                    .build();

                ProtoMessageUtils.toString(resp)
                    .ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            });

        router
            .post("/get_top_n_data")
            .blockingHandler(ctx -> {
                String contextSource = getContextSourceHeader(ctx);

                RequestBody reqBody = ctx.body();
                FetchTopNDataRequest req = ProtoMessageUtils.<
                FetchTopNDataRequest
                >toProtoMessage(
                    FetchTopNDataRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatActorService.fetchTopNData(
                        ctx.get("accountId"),
                        req.getStartTs(),
                        req.getEndTs(),
                        req.getLatestAttackList(),
                        req.getLimit(),
                        contextSource,
                        req.getStatus(),
                        ctx.request().getHeader("x-skill-eval-mode"),
                        ctx.request().getHeader("x-config-eval-mode"),
                        req.hasHostScope() ? ThreatUtils.hostScopeMatch(req.getHostScope()) : null,
                        Boolean.parseBoolean(ctx.request().getHeader("x-top-hosts-only"))
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            });

        router
            .post("/get_host_severity_counts")
            .blockingHandler(ctx -> {
                String contextSource = getContextSourceHeader(ctx);

                RequestBody reqBody = ctx.body();
                FetchHostSeverityCountsRequest req = ProtoMessageUtils.<
                FetchHostSeverityCountsRequest
                >toProtoMessage(
                    FetchHostSeverityCountsRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatActorService.fetchHostSeverityCounts(
                        ctx.get("accountId"),
                        req.getStartTs(),
                        req.getEndTs(),
                        contextSource,
                        req.getMonthBoundariesList(),
                        req.getHostFilterList()
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            });

        router
            .post("/get_skill_severity_counts")
            .blockingHandler(ctx -> {
                String contextSource = getContextSourceHeader(ctx);

                RequestBody reqBody = ctx.body();
                FetchSkillSeverityCountsRequest req = ProtoMessageUtils.<
                FetchSkillSeverityCountsRequest
                >toProtoMessage(
                    FetchSkillSeverityCountsRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatActorService.fetchSkillSeverityCounts(
                        ctx.get("accountId"),
                        req.getStartTs(),
                        req.getEndTs(),
                        contextSource,
                        req.hasHostScope() ? ThreatUtils.hostScopeMatch(req.getHostScope()) : null
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            });

        router.post("/get_atlas_overview_event_groups").blockingHandler(ctx -> {
            ListMaliciousRequestsRequest request = ProtoMessageUtils.<ListMaliciousRequestsRequest>toProtoMessage(
                ListMaliciousRequestsRequest.class, ctx.body().asString()).orElse(null);
            if (request == null) {
                ctx.response().setStatusCode(400).end("Invalid request");
                return;
            }
            Long periodStart = longHeader(ctx, "x-overview-period-start");
            Long staleBefore = longHeader(ctx, "x-overview-stale-before");
            if (periodStart == null || staleBefore == null) {
                ctx.response().setStatusCode(400).end("Invalid overview bucket headers");
                return;
            }
            Document result = guardrailOverviewService.fetchAtlasEventGroups(ctx.get("accountId"), request.getFilter(), getContextSourceHeader(ctx), !"false".equals(ctx.request().getHeader("x-overview-details")), !"false".equals(ctx.request().getHeader("x-overview-behaviour")), periodStart, staleBefore);
            ctx.response().putHeader("Content-Type", "application/json").end(result.toJson(JsonWriterSettings.builder().outputMode(JsonMode.RELAXED).build()));
        }, false);

        router.post("/get_atlas_overview_summary").blockingHandler(ctx -> {
            ListMaliciousRequestsRequest request = ProtoMessageUtils.<ListMaliciousRequestsRequest>toProtoMessage(
                ListMaliciousRequestsRequest.class, ctx.body().asString()).orElse(null);
            Long periodStart = longHeader(ctx, "x-overview-period-start");
            Long staleBefore = longHeader(ctx, "x-overview-stale-before");
            if (request == null || periodStart == null || staleBefore == null) {
                ctx.response().setStatusCode(400).end("Invalid request");
                return;
            }
            Document result = guardrailOverviewService.fetchAtlasOverviewSummary(ctx.get("accountId"), request.getFilter(), getContextSourceHeader(ctx),
                "true".equals(ctx.request().getHeader("x-overview-behaviour")), periodStart, staleBefore);
            ctx.response().putHeader("Content-Type", "application/json").end(result.toJson(JsonWriterSettings.builder().outputMode(JsonMode.RELAXED).build()));
        }, false);

        overviewRoute(router, "/get_guardrail_action_counts", guardrailOverviewService::fetchActionCounts);
        overviewRoute(router, "/get_guardrail_policy_counts", guardrailOverviewService::fetchPolicyCounts);
        overviewRoute(router, "/get_guardrail_host_policy_counts", guardrailOverviewService::fetchHostPolicyCounts);
        overviewRoute(router, "/get_guardrail_triage_time", guardrailOverviewService::fetchTriageTime);
        overviewRoute(router, "/get_guardrail_skipped_checks", skippedCheckService::fetch);
        overviewRoute(router, "/get_guardrail_needs_attention",
            (accountId, req, contextSource, hostScope) -> guardrailOverviewService.fetchNeedsAttention(accountId, req, contextSource));

        router
            .post("/fetch_threats_for_actor")
            .blockingHandler(ctx -> {
                String contextSource = getContextSourceHeader(ctx);

                RequestBody reqBody = ctx.body();
                FetchThreatsForActorRequest req = ProtoMessageUtils.<
                FetchThreatsForActorRequest
                >toProtoMessage(
                    FetchThreatsForActorRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatActorService.fetchThreatsForActor(
                        ctx.get("accountId"),
                        req,
                        contextSource
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            });

        router
            .post("/get_dashboard_top_data")
            .blockingHandler(ctx -> {
                String contextSource = getContextSourceHeader(ctx);

                RequestBody reqBody = ctx.body();
                FetchDashboardTopDataRequest req = ProtoMessageUtils.<
                FetchDashboardTopDataRequest
                >toProtoMessage(
                    FetchDashboardTopDataRequest.class,
                    reqBody.asString()
                ).orElse(null);

                if (req == null) {
                    ctx.response().setStatusCode(400).end("Invalid request");
                    return;
                }

                ProtoMessageUtils.toString(
                    threatActorService.fetchDashboardTopData(
                        ctx.get("accountId"),
                        req.getStartTs(),
                        req.getEndTs(),
                        req.getLimit(),
                        contextSource,
                        req.hasHostScope() ? ThreatUtils.hostScopeMatch(req.getHostScope()) : null
                    )
                ).ifPresent(s -> ctx.response().setStatusCode(200).end(s));
            });

        router
            .get("/fetch_session_context")
            .blockingHandler(ctx -> {
                String sessionId = ctx.request().getParam("sessionId");

                if (sessionId == null || sessionId.isEmpty()) {
                    ctx.response().setStatusCode(400).end("{\"errorMessage\": \"Session ID is required\"}");
                    return;
                }

                try {
                    com.akto.dto.agentic_sessions.SessionDocument sessionData =
                        dsService.fetchSessionContext(ctx.get("accountId"), sessionId);

                    if (sessionData == null) {
                        ctx.response().setStatusCode(404).end("{\"errorMessage\": \"Session not found\"}");
                        return;
                    }

                    // Convert to JSON and return
                    com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
                    String responseJson = mapper.writeValueAsString(
                        new java.util.HashMap<String, Object>() {{
                            put("sessionData", sessionData);
                        }}
                    );
                    ctx.response().setStatusCode(200).end(responseJson);
                } catch (Exception e) {
                    ctx.response().setStatusCode(500).end("{\"errorMessage\": \"Failed to fetch session context\"}");
                }
            });

        return router;
    }
}
