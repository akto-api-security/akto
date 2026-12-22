package com.akto.utils.weekly_report;

import java.util.Map;

import com.akto.billing.UsageMetricUtils;
import com.akto.dto.billing.FeatureAccess;
import com.akto.util.DashboardMode;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;

/**
 * The products that send a weekly report. Adding a product means adding an entry here,
 * plus its report page and that page's APIs in ReportRenderToken.
 * Each product sends at its own hour on Monday morning, in the account's timezone, so an account's reports
 * do not all arrive together: Argus at 8, Atlas at 9, then API Security at 10.
 */
public enum WeeklyReportCategory {

    AGENTIC(CONTEXT_SOURCE.AGENTIC, "Akto Argus", "Argus",
            "/dashboard/argus/report/weekly", "/dashboard/agentic-dashboard",
            UsageMetricUtils.FEATURE_SECURITY_TYPE_AGENTIC,
            "how your AI agents fared this week", 1, 8, 19),

    ENDPOINT(CONTEXT_SOURCE.ENDPOINT, "Akto Atlas", "Atlas",
            "/dashboard/atlas/report/weekly", "/dashboard/security-posture",
            UsageMetricUtils.FEATURE_ENDPOINT_SECURITY,
            "how AI is being used across your workforce this week", 1, 9, 20),

    API(CONTEXT_SOURCE.API, "Akto API Security", "API Security",
            "/dashboard/api-security/report/weekly", "/dashboard/home", null,
            "how your API security posture changed this week", 1, 10, 21);

    /** One Stigg feature switches on every product's weekly report. */
    public static final String WEEKLY_REPORT_FEATURE = "ARGUS_WEEKLY_REPORT";

    /** Opt-in for the scheduled cron on local deployments; without it, local installs never send. */
    public static final String LOCAL_CRON_ENV = "WEEKLY_REPORT_LOCAL_CRON";

    private final CONTEXT_SOURCE contextSource;
    private final String productName;      // in the subject and body: "Akto Argus"
    private final String shortName;        // the dashboard link text: "Argus dashboard"
    private final String reportPath;       // the page printed to PDF
    private final String dashboardPath;    // where the email links to
    private final String productFeature;   // the account has the product
    private final String summary;          // the one-line summary in the email body
    private final int dayOfWeek;           // when it is sent, unless the account's schedule overrides it:
    private final int testHour;
    private final int hour;                // ISO day of week (1 = Monday) and hour, in the account's timezone

    WeeklyReportCategory(CONTEXT_SOURCE contextSource, String productName, String shortName, String reportPath,
                         String dashboardPath, String productFeature, String summary, int dayOfWeek, int hour, int testHour) {
        this.contextSource = contextSource;
        this.productName = productName;
        this.shortName = shortName;
        this.reportPath = reportPath;
        this.dashboardPath = dashboardPath;
        this.productFeature = productFeature;
        this.summary = summary;
        this.dayOfWeek = dayOfWeek;
        this.hour = hour;
        this.testHour = testHour;
    }

    /** The category of the dashboard the user is in, or null when that dashboard has no weekly report. */
    public static WeeklyReportCategory fromContextSource(CONTEXT_SOURCE contextSource) {
        for (WeeklyReportCategory category : values()) {
            if (category.contextSource == contextSource) return category;
        }
        return null;
    }

    public static WeeklyReportCategory fromName(String name) {
        for (WeeklyReportCategory category : values()) {
            if (category.name().equals(name)) return category;
        }
        return null;
    }

    /**
     * Real local development: LOCAL_DEPLOY and not SaaS. SaaS also uses DASHBOARD_MODE=local_deploy
     * with IS_SAAS=true, so isLocalDeployment() alone would bypass Stigg for every SaaS account.
     */
    public static boolean isLocalDev() {
        return DashboardMode.isLocalDeployment() && !DashboardMode.isSaasDeployment();
    }

    static boolean localCronEnabled(String envValue) {
        return "true".equalsIgnoreCase(envValue) || "test".equalsIgnoreCase(envValue);
    }

    // API Security is assigned through product roles. It has no separate Stigg feature.
    private boolean isGranted(int accountId) {
        return UsageMetricUtils.getFeatureAccessSaas(accountId, WEEKLY_REPORT_FEATURE).getIsGranted()
                && (productFeature == null || UsageMetricUtils.getFeatureAccessSaas(accountId, productFeature).getIsGranted());
    }

    public boolean hasProductGrant(Map<String, FeatureAccess> grants) {
        return productFeature == null || (grants.get(productFeature) != null && grants.get(productFeature).getIsGranted());
    }

    /** Stagger test times in the same order as production, in the configured test timezone. */
    public int defaultTestHour() {
        return testHour;
    }

    /** View, manual PDF download, and report-token filter. Local dev skips Stigg. */
    public boolean isEnabledFor(int accountId) {
        return isLocalDev() || isGranted(accountId);
    }

    /** Cron create/send. Local dev needs an explicit cron mode; SaaS always uses Stigg. */
    public boolean isScheduledFor(int accountId) {
        return isScheduledFor(accountId, System.getenv(LOCAL_CRON_ENV));
    }

    /** Same as {@link #isScheduledFor(int)}; envValue is what WEEKLY_REPORT_LOCAL_CRON is set to. */
    boolean isScheduledFor(int accountId, String envValue) {
        return isLocalDev() ? localCronEnabled(envValue) : isGranted(accountId);
    }

    public CONTEXT_SOURCE getContextSource() { return contextSource; }
    public String getProductName() { return productName; }
    public String getShortName() { return shortName; }
    public String getReportPath() { return reportPath; }
    public String getDashboardPath() { return dashboardPath; }
    public String getSummary() { return summary; }
    public int getDayOfWeek() { return dayOfWeek; }
    public int getHour() { return hour; }
}
