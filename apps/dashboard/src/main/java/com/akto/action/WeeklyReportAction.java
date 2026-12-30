package com.akto.action;

import com.akto.dao.context.Context;
import com.akto.dao.reports.WeeklyReportPdfJobDao;
import com.akto.dto.reports.WeeklyReport;
import com.akto.dto.reports.WeeklyReportPdfJob;
import com.akto.utils.crons.WeeklyReportCron;
import com.akto.utils.weekly_report.WeeklyReportCategory;
import com.akto.utils.weekly_report.WeeklyReportLog;
import com.akto.utils.weekly_report.WeeklyReportTimes;
import com.akto.utils.weekly_report.WeeklyReportPolicy;
import com.akto.utils.weekly_report.WeeklyReportStore;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.StringUtils;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.regex.Pattern;

/**
 * The weekly report page downloads last week's report as a PDF using the signed-in user's session.
 * Only last week (Monday to Sunday, UTC, the same week the page shows) can be downloaded: the report
 * describes the account at the end of the week, and older weeks would mix in today's data.
 * The first call (no jobId) starts the PDF and returns a jobId; later calls with that jobId poll it.
 * A PDF shows what its requester could see when it was started, so only they can fetch it, in the same
 * account and product, and only while their access is unchanged.
 */
public class WeeklyReportAction extends UserAction {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern JOB_ID = Pattern.compile("^[0-9a-f]{32}$");

    @Getter @Setter private String jobId;
    @Getter private String status;        // IN_PROGRESS, COMPLETED, FAILED, ERROR
    @Getter private String pdf;           // base64, once COMPLETED
    @Getter private String error;

    @Getter private boolean allowed;
    // Printed on the report, which differs by role
    @Getter private String roleName;

    public String weeklyReportAccess() {
        WeeklyReportCategory category = WeeklyReportCategory.fromContextSource(Context.contextSource.get());
        allowed = WeeklyReportPolicy.canView(getSUser(), Context.accountId.get(), category);
        if (allowed) roleName = WeeklyReportPolicy.roleName(getSUser().getId(), Context.accountId.get());
        return SUCCESS.toUpperCase();
    }

    public String downloadWeeklyReportPdf() {
        WeeklyReportCategory category = WeeklyReportCategory.fromContextSource(Context.contextSource.get());
        if (category == null) {
            addActionError("This dashboard has no weekly report");
            return ERROR.toUpperCase();
        }
        if (!WeeklyReportPolicy.canView(getSUser(), Context.accountId.get(), category)) {
            if (StringUtils.isNotBlank(jobId)) cancel(category);
            addActionError("Weekly report access is not available");
            return "FORBIDDEN";
        }
        return StringUtils.isBlank(jobId) ? start(category) : poll(category);
    }

    private String start(WeeklyReportCategory category) {
        LocalDate weekStart = lastWeek(Context.now());
        jobId = newJobId();
        long started = System.nanoTime();
        try {
            String access = currentAccess();
            if (access == null) throw new WeeklyReportLog.Failure("ACCOUNT_MEMBERSHIP_REQUIRED");
            WeeklyReportPdfJobDao.instance.start(jobId, getSUser().getId(), category.name(), weekStart.toString(), access);
            String reportUrl = WeeklyReportCron.reportUrl(category, weekStart);
            PDFDownloadService.startWeeklyDownload(jobId, reportUrl, getSUser());
        } catch (Exception e) {
            cancel(category);
            WeeklyReportLog.job(jobId, "MANUAL", "SUBMIT", "FAILED", started, WeeklyReportLog.failureReason(e));
            addActionError("Could not start the PDF. Try again in a moment.");
            return ERROR.toUpperCase();
        }
        WeeklyReportLog.job(jobId, "MANUAL", "SUBMIT", "ACCEPTED", started, null);
        status = "IN_PROGRESS";
        return SUCCESS.toUpperCase();
    }

    private String poll(WeeklyReportCategory category) {
        WeeklyReportPdfJob job = JOB_ID.matcher(jobId).matches()
                ? WeeklyReportPdfJobDao.instance.findOwn(jobId, getSUser().getId(), category.name()) : null;
        if (job == null) {
            addActionError("Unknown download");
            return ERROR.toUpperCase();
        }
        if (!job.getAccessFingerprint().equals(currentAccess())) return accessChanged(category);
        JsonNode node = PDFDownloadService.pollWeeklyJob(jobId, "MANUAL", System.nanoTime());
        status = node == null || node.get("status") == null ? "ERROR" : node.get("status").textValue();
        if ("COMPLETED".equals(status)) {
            // Access can change while the printer answers
            if (!job.getAccessFingerprint().equals(currentAccess())) return accessChanged(category);
            pdf = node.get("base64PDF").textValue();
            WeeklyReportStore.save(jobId, job.getUserId(), category, job.getWeekStart(), WeeklyReport.Source.DOWNLOAD, pdf);
        } else if (!"IN_PROGRESS".equals(status)) {
            error = node != null && node.get("message") != null ? node.get("message").textValue() : "The PDF could not be generated";
        }
        return SUCCESS.toUpperCase();
    }

    private String currentAccess() {
        return WeeklyReportPolicy.accessFingerprint(getSUser(), Context.accountId.get());
    }

    /** For good: the PDF stays unavailable even if the access is given back. */
    private void cancel(WeeklyReportCategory category) {
        WeeklyReportPdfJobDao.instance.deleteOwn(jobId, getSUser().getId(), category.name());
    }

    private String accessChanged(WeeklyReportCategory category) {
        cancel(category);
        status = null;
        addActionError("Your access changed while the PDF was being prepared. Please download it again.");
        return ERROR.toUpperCase();
    }

    // The page counts weeks in UTC; this must be the week it shows.
    static LocalDate lastWeek(int now) {
        return WeeklyReportTimes.reportWeekStart(now, ZoneOffset.UTC);
    }

    private static String newJobId() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        StringBuilder hex = new StringBuilder();
        for (byte b : bytes) hex.append(String.format("%02x", b));
        return hex.toString();
    }
}
