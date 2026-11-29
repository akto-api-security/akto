package com.akto.action;

import com.akto.dao.context.Context;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.service.guardrails.AtlasGuardrailsOverviewService;
import com.akto.service.insights.InsightContext;
import com.akto.service.insights.InsightDataBundle;
import com.akto.service.insights.InsightService;
import com.mongodb.BasicDBObject;

import lombok.Getter;
import lombok.Setter;

public class AtlasGuardrailsOverviewAction extends UserAction {

    private static final LoggerMaker loggerMaker = new LoggerMaker(AtlasGuardrailsOverviewAction.class, LogDb.DASHBOARD);

    private final AtlasGuardrailsOverviewService overviewService = new AtlasGuardrailsOverviewService();
    private final InsightService insightService = new InsightService();

    @Getter @Setter private int startTimestamp;
    @Getter @Setter private int endTimestamp;
    @Setter private String summarySection;

    @Getter private BasicDBObject response = new BasicDBObject();

    public String fetchSummary() {
        try {
            InsightDataBundle bundle = insightService.getOrLoadBundle(buildCtx());
            this.response = overviewService.buildKpis(bundle, summarySection);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error building Atlas guardrails overview KPIs: " + e.getMessage());
            addActionError("Failed to build Atlas guardrails overview KPIs");
            return ERROR.toUpperCase();
        }
    }

    public String fetchTriageStatus() {
        try {
            InsightDataBundle bundle = insightService.getOrLoadBundle(buildCtx());
            this.response = overviewService.buildTriage(bundle);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error building Atlas guardrails overview triage: " + e.getMessage());
            addActionError("Failed to build Atlas guardrails overview triage");
            return ERROR.toUpperCase();
        }
    }

    public String fetchDecisionsTrend() {
        try {
            InsightDataBundle bundle = insightService.getOrLoadBundle(buildCtx());
            this.response = overviewService.buildDecisions(bundle);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error building Atlas guardrails overview decisions: " + e.getMessage());
            addActionError("Failed to build Atlas guardrails overview decisions");
            return ERROR.toUpperCase();
        }
    }

    public String fetchViolationsByPolicy() {
        try {
            InsightDataBundle bundle = insightService.getOrLoadBundle(buildCtx());
            this.response = overviewService.buildPolicies(bundle);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error building Atlas guardrails overview policies: " + e.getMessage());
            addActionError("Failed to build Atlas guardrails overview policies");
            return ERROR.toUpperCase();
        }
    }

    public String fetchViolationsSources() {
        try {
            InsightDataBundle bundle = insightService.getOrLoadBundle(buildCtx());
            this.response = overviewService.buildViolationsSources(bundle);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error building Atlas guardrails overview violations sources: " + e.getMessage());
            addActionError("Failed to build Atlas guardrails overview violations sources");
            return ERROR.toUpperCase();
        }
    }

    public String fetchTopAgenticAssets() {
        try {
            InsightDataBundle bundle = insightService.getOrLoadBundle(buildCtx());
            this.response = overviewService.buildTopAgenticAssets(bundle);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error building Atlas guardrails overview top agentic assets: " + e.getMessage());
            addActionError("Failed to build Atlas guardrails overview top agentic assets");
            return ERROR.toUpperCase();
        }
    }

    private InsightContext buildCtx() {
        if (endTimestamp == 0) endTimestamp = Context.now();
        return new InsightContext(Context.accountId.get(), Context.userId.get(), Context.contextSource.get(),
                startTimestamp, endTimestamp);
    }

    @Override
    public String execute() {
        return SUCCESS.toUpperCase();
    }

    public String fetchTopEmployees() {
        try {
            InsightDataBundle bundle = insightService.getOrLoadBundle(buildCtx());
            this.response = overviewService.buildTopEmployees(bundle);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error building Atlas guardrails overview top employees: " + e.getMessage());
            addActionError("Failed to build Atlas guardrails overview top employees");
            return ERROR.toUpperCase();
        }
    }

    public String fetchAttention() {
        try {
            InsightDataBundle bundle = insightService.getOrLoadBundle(buildCtx());
            this.response = overviewService.buildAttention(bundle);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error building Atlas guardrails overview attention: " + e.getMessage());
            addActionError("Failed to build Atlas guardrails overview attention");
            return ERROR.toUpperCase();
        }
    }
}
