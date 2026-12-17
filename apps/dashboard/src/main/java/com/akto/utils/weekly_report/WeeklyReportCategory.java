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
            UsageMetricUtils.FEATURE_SECURITY_TYPE_AGENTIC,
            "how your AI agents fared this week", 1, 8),

    ENDPOINT(CONTEXT_SOURCE.ENDPOINT, "Akto Atlas", "Atlas",
            "/dashboard/atlas/report/weekly", "/dashboard/endpoint-dashboard",
            UsageMetricUtils.FEATURE_ENDPOINT_SECURITY,
            "how AI is being used across your workforce this week", 1, 9);

    /** One Stigg feature switches on every product's weekly report. */
    public static final String WEEKLY_REPORT_FEATURE = "ARGUS_WEEKLY_REPORT";

    private final CONTEXT_SOURCE contextSource;
    private final String productName;      // in the subject and body: "Akto Argus"
    private final String shortName;        // the dashboard link text: "Argus dashboard"
    private final String reportPath;       // the page printed to PDF
    private final String dashboardPath;    // where the email links to
    private final String productFeature;   // the account has the product
    private final String summary;          // the one-line summary in the email body
    private final int dayOfWeek;           // when it is sent, unless the account's schedule overrides it:
    private final int hour;                // ISO day of week (1 = Monday) and hour, in the account's timezone

    WeeklyReportCategory(CONTEXT_SOURCE contextSource, String productName, String shortName, String reportPath,
                         String dashboardPath, String productFeature, String summary, int dayOfWeek, int hour) {
        this.contextSource = contextSource;
        this.productName = productName;
        this.shortName = shortName;
        this.reportPath = reportPath;
        this.dashboardPath = dashboardPath;
        this.productFeature = productFeature;
        this.summary = summary;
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

    /** Both billing features must be granted: the product itself and the shared weekly report flag. */
    public boolean isEnabledFor(int accountId) {
        if (DashboardMode.isLocalDeployment()) {
            return true;
        }
        return UsageMetricUtils.getFeatureAccessSaas(accountId, productFeature).getIsGranted()
                && UsageMetricUtils.getFeatureAccessSaas(accountId, WEEKLY_REPORT_FEATURE).getIsGranted();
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
