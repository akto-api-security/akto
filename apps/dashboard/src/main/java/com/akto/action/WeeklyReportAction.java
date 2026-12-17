package com.akto.action;

import com.akto.dao.RBACDao;
import com.akto.dao.context.Context;
import com.akto.dto.RBAC;
import com.akto.listener.InitializerListener;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.utils.ReportRenderToken;
import com.akto.utils.crons.WeeklyReportCron;
import com.akto.utils.weekly_report.WeeklyReportCategory;
import com.akto.utils.weekly_report.WeeklyReportLog;
import com.akto.utils.weekly_report.WeeklyReportTimes;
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
 */
public class WeeklyReportAction extends UserAction {

    private static final SecureRandom RANDOM = new SecureRandom();
    // Random and only returned to the user who started the job, so another user cannot guess one to poll
    private static final Pattern JOB_ID = Pattern.compile("^[0-9a-f]{32}$");

    @Getter @Setter private String jobId;
    @Getter private String status;        // IN_PROGRESS, COMPLETED, FAILED, ERROR
    @Getter private String pdf;           // base64, once COMPLETED
    @Getter private String error;

    public String downloadWeeklyReportPdf() {
        CONTEXT_SOURCE source = Context.contextSource.get();
        // The existing interceptors check the weekly entitlement and sync RBAC on submit and poll.
        if (source == CONTEXT_SOURCE.API && (getSUser() == null
                || RBACDao.getCurrentRoleForUser(getSUser().getId(), Context.accountId.get()) != RBAC.Role.ADMIN)) {
            addActionError("The weekly report is available to API Security admins only");
            return ERROR.toUpperCase();
        }
        WeeklyReportCategory category = WeeklyReportCategory.fromContextSource(source);
        if (source != CONTEXT_SOURCE.API && category == null) {
            addActionError("This dashboard has no weekly report");
            return ERROR.toUpperCase();
        }
        return StringUtils.isBlank(jobId) ? start(source, category) : poll();
    }

    private String start(CONTEXT_SOURCE source, WeeklyReportCategory category) {
        LocalDate weekStart = lastWeek(Context.now());
        jobId = newJobId();
        long started = System.nanoTime();
        try {
            String reportUrl = source == CONTEXT_SOURCE.API ? apiReportUrl(weekStart)
                    : WeeklyReportCron.reportUrl(category, weekStart);
            PDFDownloadService.startWeeklyDownload(jobId, reportUrl, getSUser());
        } catch (Exception e) {
            WeeklyReportLog.job(jobId, "MANUAL", "SUBMIT", "FAILED", started, WeeklyReportLog.failureReason(e));
            addActionError("Could not start the PDF. Try again in a moment.");
            return ERROR.toUpperCase();
        }
        WeeklyReportLog.job(jobId, "MANUAL", "SUBMIT", "ACCEPTED", started, null);
        status = "IN_PROGRESS";
        return SUCCESS.toUpperCase();
    }

    // Use the same print page and base URL as Argus without registering an API email schedule.
    private static String apiReportUrl(LocalDate weekStart) {
        String base = StringUtils.defaultIfBlank(System.getenv("WEEKLY_REPORT_RENDER_URL"),
                InitializerListener.getDashboardBaseUrl());
        return base + ReportRenderToken.PAGE_PATH + "?category=" + CONTEXT_SOURCE.API.name() + "&week=" + weekStart;
    }

    private String poll() {
        if (!JOB_ID.matcher(jobId).matches()) {
            addActionError("Unknown download");
            return ERROR.toUpperCase();
        }
        JsonNode node = PDFDownloadService.pollWeeklyJob(jobId, "MANUAL", System.nanoTime());
        status = node == null || node.get("status") == null ? "ERROR" : node.get("status").textValue();
        if ("COMPLETED".equals(status)) {
            pdf = node.get("base64PDF").textValue();
        } else if (!"IN_PROGRESS".equals(status)) {
            error = node != null && node.get("message") != null ? node.get("message").textValue() : "The PDF could not be generated";
        }
        return SUCCESS.toUpperCase();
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
