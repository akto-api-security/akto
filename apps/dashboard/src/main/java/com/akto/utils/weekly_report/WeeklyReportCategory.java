package com.akto.utils.weekly_report;

import com.akto.billing.UsageMetricUtils;
import com.akto.util.DashboardMode;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;

/**
 * The products that send a weekly report. Adding a product (API Security) means adding an entry here,
 * plus its report page and that page's APIs in ReportRenderToken.
 * Each product sends at its own hour on Monday morning, in the account's timezone, so an account's reports
 * do not all arrive together: Argus at 8, Atlas at 9, then API Security at 10 when it is added.
 */
public enum WeeklyReportCategory {

    AGENTIC(CONTEXT_SOURCE.AGENTIC, "Akto Argus", "Argus",
            "/dashboard/argus/report/weekly", "/dashboard/agentic-dashboard",
            UsageMetricUtils.FEATURE_SECURITY_TYPE_AGENTIC, "ARGUS_WEEKLY_REPORT",
            "how your AI agents fared this week", false, 1, 8),

    ENDPOINT(CONTEXT_SOURCE.ENDPOINT, "Akto Atlas", "Atlas",
            "/dashboard/atlas/report/weekly", "/dashboard/endpoint-dashboard",
            UsageMetricUtils.FEATURE_ENDPOINT_SECURITY, "ATLAS_WEEKLY_REPORT",
            "how AI is being used across your workforce this week", true, 1, 9);

    private final CONTEXT_SOURCE contextSource;
    private final String productName;      // in the subject and body: "Akto Argus"
    private final String shortName;        // the dashboard link text: "Argus dashboard"
    private final String reportPath;       // the page printed to PDF
    private final String dashboardPath;    // where the email links to
    private final String productFeature;   // the account has the product
    private final String reportFeature;    // the weekly report is switched on for the account
    private final String summary;          // the one-line summary in the email body
    private final boolean localDeploymentAllowed; // local dashboards may use this report without Stigg
    private final int dayOfWeek;           // when it is sent, unless the account's schedule overrides it:
    private final int hour;                // ISO day of week (1 = Monday) and hour, in the account's timezone

    WeeklyReportCategory(CONTEXT_SOURCE contextSource, String productName, String shortName, String reportPath,
                         String dashboardPath, String productFeature, String reportFeature, String summary,
                         boolean localDeploymentAllowed, int dayOfWeek, int hour) {
        this.contextSource = contextSource;
        this.productName = productName;
        this.shortName = shortName;
        this.reportPath = reportPath;
        this.dashboardPath = dashboardPath;
        this.productFeature = productFeature;
        this.reportFeature = reportFeature;
        this.summary = summary;
        this.localDeploymentAllowed = localDeploymentAllowed;
        this.dayOfWeek = dayOfWeek;
        this.hour = hour;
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

    /** Both billing features must be granted: the product itself and its weekly report. */
    public boolean isEnabledFor(int accountId) {
        if (localDeploymentAllowed && DashboardMode.isLocalDeployment()) {
            return true;
        }
        return UsageMetricUtils.getFeatureAccessSaas(accountId, productFeature).getIsGranted()
                && UsageMetricUtils.getFeatureAccessSaas(accountId, reportFeature).getIsGranted();
    }

    public CONTEXT_SOURCE getContextSource() { return contextSource; }
    public String getProductName() { return productName; }
    public String getShortName() { return shortName; }
    public String getReportPath() { return reportPath; }
    public String getDashboardPath() { return dashboardPath; }
    public String getReportFeature() { return reportFeature; }
    public String getSummary() { return summary; }
    public int getDayOfWeek() { return dayOfWeek; }
    public int getHour() { return hour; }
}
