package com.akto.utils.weekly_report;

import com.akto.dao.context.Context;
import com.akto.log.LoggerMaker;
import com.akto.utils.ReportRenderToken;
import com.fasterxml.jackson.databind.JsonNode;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import javax.servlet.http.HttpServletRequest;

/** Correlate the printer and dashboard without exposing a usable PDF download ID. */
public final class WeeklyReportLog {
    private static final LoggerMaker LOG = new LoggerMaker(WeeklyReportLog.class, LoggerMaker.LogDb.DASHBOARD);
    private static final Pattern JOB = Pattern.compile("[0-9a-f]{24}([0-9a-f]{8})?");
    private static final Pattern TRACE = Pattern.compile("[0-9a-f]{12}");
    public static final String TRACE_HEADER = "x-akto-report-trace";

    private WeeklyReportLog() {}

    public static String traceId(String jobId) {
        return jobId != null && JOB.matcher(jobId).matches() ? jobId.substring(jobId.length() - 12) : "unknown";
    }

    /** A controlled diagnostic. Third-party exception messages may contain request data. */
    public static final class Failure extends IllegalStateException {
        public Failure(String diagnostic) {
            super(diagnostic);
        }
    }

    public static String failureReason(Exception e) {
        return e instanceof Failure ? e.getMessage() : e.getClass().getSimpleName();
    }

    // Pass only fixed event names and exception types, never printer messages or response bodies.
    public static void job(String jobId, String mode, String stage, String outcome, long started, String failure) {
        String message = "[WeeklyReport] traceId=" + traceId(jobId) + " mode=" + mode
                + " accountId=" + Context.accountId.get() + " stage=" + stage + " status=" + outcome
                + " elapsedMs=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        if (failure == null) LOG.info(message);
        else LOG.warnAndAddToDb(message + " reason=" + failure);
    }

    public static String printerFailure(JsonNode response) {
        if (response == null) return "NO_RESPONSE";
        if ("COMPLETED".equals(response.path("status").asText()) && !response.hasNonNull("base64PDF")) return "MISSING_PDF";
        String message = response.path("message").asText("");
        if (message.startsWith("Report navigation failed: 403")) return "NAVIGATION_403";
        if (message.startsWith("Report navigation failed")) return "NAVIGATION_FAILED";
        if (message.startsWith("Report page was redirected")) return "UNEXPECTED_REDIRECT";
        if (message.startsWith("Report page requests failed")) return "DASHBOARD_REQUEST_FAILED";
        if (message.startsWith("Report page did not finish loading")) return "RENDER_TIMEOUT";
        if (message.contains("waiting for the WS endpoint")) return "BROWSER_START_TIMEOUT";
        return response.hasNonNull("status") ? "PRINTER_ERROR" : "MISSING_STATUS";
    }

    public static String tokenFailure(Exception e) {
        if (e instanceof ExpiredJwtException) return "TOKEN_EXPIRED";
        if (e instanceof io.jsonwebtoken.security.SignatureException) return "TOKEN_SIGNATURE_INVALID";
        return (e instanceof JwtException ? "TOKEN_INVALID" : "TOKEN_VERIFICATION_FAILED")
                + " exception=" + e.getClass().getSimpleName();
    }

    public static void authFailure(HttpServletRequest request, String reason, int status) {
        String message = authMessage(request, reason, status);
        if (message != null) LOG.warnAndAddToDb(message);
    }

    static String authMessage(HttpServletRequest request, String reason, int status) {
        String path = request.getRequestURI();
        String token = request.getHeader(ReportRenderToken.HEADER);
        boolean scheduled = token != null && !token.isEmpty();
        String trace = request.getHeader(TRACE_HEADER);
        boolean hasTrace = trace != null && TRACE.matcher(trace).matches();
        boolean page = ReportRenderToken.PAGE_PATH.equals(path);
        // Older printers send no trace. Only the dedicated page identifies their manual requests.
        if (!scheduled && !page && !(ReportRenderToken.isAllowedPath(path)
                && (hasTrace || request.getHeader("x-akto-report-account") != null))) return null;
        String mode = scheduled ? "SCHEDULED" : request.getHeader("access-token") != null ? "MANUAL" : "UNKNOWN";
        return "[WeeklyReport] traceId=" + (hasTrace ? trace : "unknown") + " mode=" + mode
                + " stage=AUTH status=FAILED reason=" + reason + " httpStatus=" + status
                + " path=" + (ReportRenderToken.isAllowedPath(path) ? path : "unlisted");
    }
}
