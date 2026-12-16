package com.akto.action;

import java.net.URL;
import java.util.HashMap;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;

import org.apache.struts2.ServletActionContext;
import org.bson.types.ObjectId;
import org.json.JSONObject;

import com.akto.ApiRequest;
import com.akto.dao.AccountsContextDao;
import com.akto.dao.context.Context;
import com.akto.dto.User;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.utils.Token;
import com.akto.utils.weekly_report.WeeklyReportLog;
import com.fasterxml.jackson.databind.JsonNode;
import com.mongodb.MongoCommandException;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;

public class PDFDownloadService {

    private static final LoggerMaker loggerMaker = new LoggerMaker(PDFDownloadService.class, LogDb.DASHBOARD);

    public static class PDFDownloadResult {
        private String pdf;
        private String status;
        private String error;
        private String reportId;

        public PDFDownloadResult(String pdf, String status, String error, String reportId) {
            this.pdf = pdf;
            this.status = status;
            this.error = error;
            this.reportId = reportId;
        }

        public String getPdf() {
            return pdf;
        }

        public String getStatus() {
            return status;
        }

        public String getError() {
            return error;
        }

        public String getReportId() {
            return reportId;
        }
    }

    private static final String DOWNLOAD_REPORT_PDF_PATH = "/downloadReportPDF";
    private static final int RENDER_POLL_SECONDS = 5;

    /** Starts a PDF job on puppeteer-replay (body with reportUrl) or polls one (body with only reportId). */
    private static JsonNode callPuppeteer(JSONObject requestBody) {
        String url = System.getenv("PUPPETEER_REPLAY_SERVICE_URL") + DOWNLOAD_REPORT_PDF_PATH;
        return ApiRequest.postRequest(new HashMap<>(), url, requestBody.toString());
    }

    // Interactive downloads share the authenticated request's session with the printer.
    private static JSONObject sessionReportRequest(String jobId, String reportUrl, User user) throws Exception {
        HttpServletRequest request = ServletActionContext.getRequest();
        HttpSession session = request.getSession();
        String accessToken = Token.generateAccessToken(user.getLogin(), "true");
        if (request.getHeader("X-API-KEY") != null) {
            session.setAttribute("login", Context.now());
        }
        return new JSONObject()
                .put("reportId", jobId)
                .put("reportUrl", reportUrl)
                .put("accessToken", accessToken)
                .put("jsessionId", session.getId());
    }

    static void startWeeklyDownload(String jobId, String reportUrl, User user) throws Exception {
        JSONObject start = sessionReportRequest(jobId, reportUrl, user)
                .put("accountId", Context.accountId.get())
                .put("contextSource", Context.contextSource.get().name());
        startWeeklyJob(start);
    }

    private static void startWeeklyJob(JSONObject start) {
        JsonNode result = callPuppeteer(start);
        if (result == null || !"IN_PROGRESS".equals(result.path("status").asText())) {
            throw new WeeklyReportLog.Failure(result == null ? "NO_PRINTER_RESPONSE" : "PRINTER_REJECTED");
        }
    }

    /**
     * Starts printing a report page to PDF without a logged-in user: puppeteer-replay opens the page with the
     * given report token. The PDF is then fetched with {@link #pollReportPdf} under the same job id.
     */
    public static void startReportPdf(String jobId, String reportUrl, String reportToken) {
        JSONObject start = new JSONObject();
        start.put("reportId", jobId);
        start.put("reportUrl", reportUrl);
        start.put("reportToken", reportToken);
        startWeeklyJob(start);
    }

    /** puppeteer-replay's state of a job: status (IN_PROGRESS, COMPLETED, FAILED, ERROR), base64PDF, message. */
    public static JsonNode pollReportPdf(String jobId) {
        JSONObject poll = new JSONObject();
        poll.put("reportId", jobId);
        return callPuppeteer(poll);
    }

    // Manual downloads poll in separate requests. Only scheduled jobs can measure the whole render here.
    static JsonNode pollWeeklyJob(String jobId, String mode, long started) {
        JsonNode node;
        try {
            node = pollReportPdf(jobId);
        } catch (RuntimeException e) {
            WeeklyReportLog.job(jobId, mode, "POLL", "FAILED", started, WeeklyReportLog.failureReason(e));
            throw e;
        }
        String status = node == null ? "" : node.path("status").asText("");
        String stage = "MANUAL".equals(mode) ? "POLL" : "RENDER";
        if ("COMPLETED".equals(status) && node.hasNonNull("base64PDF")) {
            WeeklyReportLog.job(jobId, mode, stage, "COMPLETED", started, null);
        } else if (!"IN_PROGRESS".equals(status)) {
            WeeklyReportLog.job(jobId, mode, stage, "FAILED", started, WeeklyReportLog.printerFailure(node));
        }
        return node;
    }

    /** Prints a report page to PDF with a report token; blocks until it is ready and returns it base64-encoded. */
    public static String renderReportPdf(String reportUrl, String reportToken, int timeoutSeconds) throws Exception {
        String reportId = new ObjectId().toHexString();
        long started = System.nanoTime();
        try {
            startReportPdf(reportId, reportUrl, reportToken);
        } catch (RuntimeException e) {
            WeeklyReportLog.job(reportId, "SCHEDULED", "SUBMIT", "FAILED", started, WeeklyReportLog.failureReason(e));
            throw e;
        }
        WeeklyReportLog.job(reportId, "SCHEDULED", "SUBMIT", "ACCEPTED", started, null);

        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(RENDER_POLL_SECONDS * 1000L);
            JsonNode node = pollWeeklyJob(reportId, "SCHEDULED", started);
            String status = node == null || node.get("status") == null ? null : node.get("status").textValue();
            if ("COMPLETED".equals(status)) {
                return node.get("base64PDF").textValue();
            }
            if (status == null || "FAILED".equals(status) || "ERROR".equals(status)) {
                String reason = WeeklyReportLog.printerFailure(node);
                throw new WeeklyReportLog.Failure("PDF generation failed, traceId=" + WeeklyReportLog.traceId(reportId) + " reason=" + reason);
            }
        }
        WeeklyReportLog.job(reportId, "SCHEDULED", "RENDER", "FAILED", started, "POLL_TIMEOUT");
        throw new WeeklyReportLog.Failure("PDF generation timed out after " + timeoutSeconds + "s, traceId=" + WeeklyReportLog.traceId(reportId));
    }

    public static <T> PDFDownloadResult downloadPDF(
            String reportId,
            String organizationName,
            String reportDate,
            String reportUrl,
            String username,
            boolean firstPollRequest,
            AccountsContextDao<T> dao,
            String pdfReportStringField,
            User user,
            String reportType) {

        if (reportUrl == null || reportUrl.isEmpty()) {
            return new PDFDownloadResult(null, "ERROR", "Report URL cannot be empty", reportId);
        }

        String reportUrlId;
        try {
            String path = new URL(reportUrl).getPath();
            String[] segments = path.split("/");
            reportUrlId = segments[segments.length - 1];
        } catch (Exception e) {
            return new PDFDownloadResult(null, "ERROR", "Report URL cannot be empty", reportId);
        }

        if (!ObjectId.isValid(reportUrlId)) {
            return new PDFDownloadResult(null, "ERROR", "Report URL is invalid", reportId);
        }

        ObjectId reportUrlIdObj = new ObjectId(reportUrlId);

        if (firstPollRequest) {
            try {
                T report = dao.findOne(Filters.eq("_id", reportUrlIdObj));
                if (report != null) {
                    java.lang.reflect.Method getter = report.getClass().getMethod("getPdfReportString");
                    String existingPdf = (String) getter.invoke(report);
                    if (existingPdf != null && !existingPdf.isEmpty()) {
                        return new PDFDownloadResult(existingPdf, "COMPLETED", null, reportId);
                    }
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error checking existing PDF for " + reportType + " download", LogDb.DASHBOARD);
            }
        }

        if (reportId == null) {
            reportId = new ObjectId().toHexString();
            loggerMaker.debugAndAddToDb("Triggering " + reportType + " download for report id - " + reportId, LogDb.DASHBOARD);

            try {
                JSONObject requestBody = sessionReportRequest(reportId, reportUrl, user);
                requestBody.put("username", username);
                requestBody.put("organizationName", organizationName);
                requestBody.put("reportDate", reportDate);
                JsonNode node = callPuppeteer(requestBody);
                String status = node.get("status").textValue();
                return new PDFDownloadResult(null, status, null, reportId);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error while triggering " + reportType + " download for report id - " + reportId, LogDb.DASHBOARD);
                return new PDFDownloadResult(null, "ERROR", e.getMessage(), reportId);
            }
        } else {
            loggerMaker.debugAndAddToDb("Polling " + reportType + " download status for report id - " + reportId, LogDb.DASHBOARD);

            try {
                String url = System.getenv("PUPPETEER_REPLAY_SERVICE_URL") + "/downloadReportPDF";
                JSONObject requestBody = new JSONObject();
                requestBody.put("reportId", reportId);
                String reqData = requestBody.toString();
                JsonNode node = ApiRequest.postRequest(new HashMap<>(), url, reqData);

                if (node == null) {
                    return new PDFDownloadResult(null, "ERROR", "The report is too large to save. Please reduce its size and try again.", reportId);
                }

                String status = node.get("status").textValue();
                loggerMaker.debugAndAddToDb(reportType + " download status for report id - " + reportId + " - " + status, LogDb.DASHBOARD);

                if (status.equals("COMPLETED")) {
                    loggerMaker.debugAndAddToDb(reportType + " download status for report id - " + reportId + " completed. Attaching pdf in response", LogDb.DASHBOARD);
                    String pdf = node.get("base64PDF").textValue();
                    try {
                        dao.updateOne(Filters.eq("_id", reportUrlIdObj), Updates.set(pdfReportStringField, pdf));
                        return new PDFDownloadResult(pdf, "COMPLETED", null, reportId);
                    } catch (Exception e) {
                        loggerMaker.errorAndAddToDb("Error: " + e.getMessage() + ", while updating report binary for reportId: " + reportId, LogDb.DASHBOARD);
                        String errorMsg;
                        if (e instanceof MongoCommandException) {
                            MongoCommandException mongoException = (MongoCommandException) e;
                            if (mongoException.getCode() == 17420) {
                                errorMsg = "The report is too large to save. Please reduce its size and try again.";
                            } else {
                                errorMsg = "A database error occurred while saving the report. Try again later.";
                            }
                        } else {
                            errorMsg = "An error occurred while updating the report in DB. Please try again.";
                        }
                        return new PDFDownloadResult(pdf, "ERROR", errorMsg, reportId);
                    }
                } else if (status.equals("FAILED")) {
                    return new PDFDownloadResult(null, "ERROR", "PDF generation failed", reportId);
                }

                return new PDFDownloadResult(null, status, null, reportId);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error while polling " + reportType + " download for report id - " + reportId, LogDb.DASHBOARD);
                return new PDFDownloadResult(null, "ERROR", e.getMessage(), reportId);
            }
        }
    }
}
