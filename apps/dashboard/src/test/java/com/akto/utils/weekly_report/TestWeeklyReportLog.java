package com.akto.utils.weekly_report;

import com.akto.utils.ReportRenderToken;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.security.SignatureException;
import javax.servlet.http.HttpServletRequest;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class TestWeeklyReportLog {
    @Test
    public void matchesPrinterSuffixWithoutExposingTheDownloadId() {
        assertEquals("abcdef123456", WeeklyReportLog.traceId("0123456789abcdef0123abcdef123456"));
        assertEquals("abcdef123456", WeeklyReportLog.traceId("0123456789ababcdef123456"));
        assertEquals("unknown", WeeklyReportLog.traceId("untrusted\nvalue"));
    }

    @Test
    public void correlatesManualRequestsWithoutLoggingCredentials() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/fetchArgusPostureSummary");
        when(request.getHeader("access-token")).thenReturn("sensitive");
        assertNull(WeeklyReportLog.authMessage(request, "SESSION_NOT_FOUND", 403));
        when(request.getHeader(WeeklyReportLog.TRACE_HEADER)).thenReturn("abcdef123456");
        String message = WeeklyReportLog.authMessage(request, "SESSION_NOT_FOUND", 403);
        assertTrue(message.contains("traceId=abcdef123456 mode=MANUAL"));
        assertTrue(message.contains("reason=SESSION_NOT_FOUND httpStatus=403"));
        assertFalse(message.contains("sensitive"));
        when(request.getRequestURI()).thenReturn("/dashboard/observe/inventory");
        assertNull(WeeklyReportLog.authMessage(request, "SESSION_NOT_FOUND", 302));
    }

    @Test
    public void olderPrinterAndUntrustedInputsAreSafe() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn(WeeklyReportCategory.AGENTIC.getReportPath());
        when(request.getHeader("access-token")).thenReturn("sensitive");
        assertTrue(WeeklyReportLog.authMessage(request, "SESSION_NOT_FOUND", 302).contains("traceId=unknown mode=MANUAL"));
        when(request.getHeader(ReportRenderToken.HEADER)).thenReturn("sensitive");
        when(request.getHeader(WeeklyReportLog.TRACE_HEADER)).thenReturn("sensitive\nspoofed");
        when(request.getRequestURI()).thenReturn("/unknown/sensitive");
        String message = WeeklyReportLog.authMessage(request, "ROUTE_NOT_ALLOWED", 403);
        assertTrue(message.contains("traceId=unknown mode=SCHEDULED"));
        assertTrue(message.contains("path=unlisted"));
        assertFalse(message.contains("sensitive"));
        assertFalse(message.contains("\n"));
    }

    @Test
    public void tokenFailuresUseTheExceptionTypeWithoutCopyingItsMessage() {
        assertEquals("TOKEN_EXPIRED", WeeklyReportLog.tokenFailure(new ExpiredJwtException(null, null, "sensitive")));
        assertEquals("TOKEN_SIGNATURE_INVALID", WeeklyReportLog.tokenFailure(new SignatureException("sensitive")));
    }

    @Test
    public void classifiesFailuresWithoutCopyingPrinterMessages() {
        assertEquals("NO_RESPONSE", WeeklyReportLog.printerFailure(null));
        var response = JsonNodeFactory.instance.objectNode().put("status", "FAILED");
        assertEquals("NAVIGATION_403", WeeklyReportLog.printerFailure(response.put("message", "Report navigation failed: 403 sensitive")));
        assertEquals("RENDER_TIMEOUT", WeeklyReportLog.printerFailure(response.put("message", "Report page did not finish loading")));
        assertEquals("PRINTER_ERROR", WeeklyReportLog.printerFailure(response.put("message", "sensitive\nerror")));
        assertEquals("MISSING_PDF", WeeklyReportLog.printerFailure(response.put("status", "COMPLETED")));
    }
}
