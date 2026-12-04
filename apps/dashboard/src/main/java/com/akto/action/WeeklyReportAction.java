package com.akto.action;

import com.akto.dao.context.Context;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.utils.ReportRenderToken;
import com.akto.utils.crons.WeeklyReportCron;
import com.akto.utils.weekly_report.WeeklyReportCategory;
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
 * The weekly report page in the dashboard: downloads last week's report as a PDF, printed exactly as the
 * weekly email's (puppeteer-replay with a report token), with the logged-in user's own access.
 * Only last week (Monday to Sunday, UTC, the same week the page shows) can be downloaded: the report
 * describes the account at the end of the week, and older weeks would mix in today's data.
 * The first call (no jobId) starts the PDF and returns a jobId; later calls with that jobId poll it.
 */
public class WeeklyReportAction extends UserAction {

    private static final LoggerMaker logger = new LoggerMaker(WeeklyReportAction.class, LogDb.DASHBOARD);
    private static final SecureRandom RANDOM = new SecureRandom();
    // Random and only returned to the user who started the job, so another user cannot guess one to poll
    private static final Pattern JOB_ID = Pattern.compile("^[0-9a-f]{32}$");

    @Getter @Setter private String jobId;
    @Getter private String status;        // IN_PROGRESS, COMPLETED, FAILED, ERROR
    @Getter private String pdf;           // base64, once COMPLETED
    @Getter private String error;

    public String downloadWeeklyReportPdf() {
        return StringUtils.isBlank(jobId) ? start() : poll();
    }

    private String start() {
        WeeklyReportCategory category = WeeklyReportCategory.fromContextSource(Context.contextSource.get());
        if (category == null) {
            addActionError("This dashboard has no weekly report");
            return ERROR.toUpperCase();
        }
        LocalDate weekStart = lastWeek(Context.now());
        jobId = newJobId();
        try {
            String token = ReportRenderToken.create(getSUser().getLogin(), Context.accountId.get(), category.getContextSource().name());
            PDFDownloadService.startReportPdf(jobId, WeeklyReportCron.reportUrl(category, weekStart), token);
        } catch (Exception e) {
            logger.errorAndAddToDb(e, "Could not start the weekly report PDF for account " + Context.accountId.get());
            addActionError("Could not start the PDF. Try again in a moment.");
            return ERROR.toUpperCase();
        }
        status = "IN_PROGRESS";
        return SUCCESS.toUpperCase();
    }

    private String poll() {
        if (!JOB_ID.matcher(jobId).matches()) {
            addActionError("Unknown download");
            return ERROR.toUpperCase();
        }
        JsonNode node = PDFDownloadService.pollReportPdf(jobId);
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
