package com.akto.action;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;

import org.apache.struts2.ActionContext;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;

import com.akto.ApiRequest;
import com.akto.dao.RBACDao;
import com.akto.dao.context.Context;
import com.akto.dto.RBAC;
import com.akto.dto.User;
import com.akto.util.DashboardMode;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.utils.Token;
import com.akto.utils.weekly_report.WeeklyReportCategory;
import com.akto.utils.weekly_report.WeeklyReportLog;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

public class TestWeeklyReportAction {

    @Before
    public void setup() {
        Context.accountId.set(1_000_000);
        Context.contextSource.set(CONTEXT_SOURCE.AGENTIC);
    }

    @Test
    public void manualDownloadUsesTheCurrentLoginAndAccount() throws Exception {
        assertSessionDownload(CONTEXT_SOURCE.AGENTIC);
    }

    @Test
    public void apiSecurityUsesTheSamePrinterAndSession() throws Exception {
        assertSessionDownload(CONTEXT_SOURCE.API);
    }

    @Test
    public void apiSecurityDoesNotCreateAScheduledCategory() {
        assertNull(WeeklyReportCategory.fromContextSource(CONTEXT_SOURCE.API));
        assertNull(WeeklyReportCategory.fromName("API"));
    }

    private void assertSessionDownload(CONTEXT_SOURCE source) throws Exception {
        Context.contextSource.set(source);
        User user = new User();
        user.setLogin("report-admin");
        WeeklyReportAction action = new WeeklyReportAction();
        action.setSession(Collections.singletonMap("user", user));
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpSession session = mock(HttpSession.class);
        when(request.getSession()).thenReturn(session);
        when(session.getId()).thenReturn("current-session");
        AtomicReference<JSONObject> payload = new AtomicReference<>();
        ActionContext previous = ActionContext.getContext();
        ActionContext.of().withServletRequest(request).bind();
        try (MockedStatic<DashboardMode> mode = mockStatic(DashboardMode.class);
             MockedStatic<RBACDao> roles = mockStatic(RBACDao.class);
             MockedStatic<Token> tokens = mockStatic(Token.class);
             MockedStatic<ApiRequest> client = mockStatic(ApiRequest.class)) {
            mode.when(DashboardMode::isSaasDeployment).thenReturn(true);
            roles.when(() -> RBACDao.getCurrentRoleForUser(user.getId(), 1_000_000)).thenReturn(RBAC.Role.ADMIN);
            tokens.when(() -> Token.generateAccessToken(user.getLogin(), "true")).thenReturn("login-token");
            client.when(() -> ApiRequest.postRequest(anyMap(), anyString(), anyString())).thenAnswer(call -> {
                payload.set(new JSONObject((String) call.getArgument(2)));
                return JsonNodeFactory.instance.objectNode().put("status", "IN_PROGRESS");
            });
            assertEquals("SUCCESS", action.downloadWeeklyReportPdf());
        } finally {
            if (previous == null) ActionContext.clear();
            else previous.bind();
        }
        JSONObject job = payload.get();
        assertEquals(action.getJobId(), job.getString("reportId"));
        assertTrue(job.getString("reportUrl").contains("/dashboard/argus/report/weekly?category=" + source.name() + "&week="));
        assertEquals("login-token", job.getString("accessToken"));
        assertEquals("current-session", job.getString("jsessionId"));
        assertEquals(1_000_000, job.getInt("accountId"));
        assertEquals(source.name(), job.getString("contextSource"));
        assertFalse(job.has("reportToken"));
    }

    @Test
    public void rejectedScheduledJobDoesNotExposeThePrinterResponse() throws Exception {
        var rejected = JsonNodeFactory.instance.objectNode().put("status", "FAILED").put("message", "sensitive");
        try (MockedStatic<ApiRequest> client = mockStatic(ApiRequest.class)) {
            client.when(() -> ApiRequest.postRequest(anyMap(), anyString(), anyString())).thenReturn(rejected);
            try {
                PDFDownloadService.renderReportPdf("weekly", "sensitive", 0);
                org.junit.Assert.fail("Rejected submission should fail immediately");
            } catch (WeeklyReportLog.Failure e) {
                assertEquals("PRINTER_REJECTED", WeeklyReportLog.failureReason(e));
            }
        }
        assertEquals("RuntimeException", WeeklyReportLog.failureReason(new RuntimeException("sensitive")));
    }

    @Test
    public void manualPollLogsTerminalFailureWithoutChangingTheResponse() {
        WeeklyReportAction action = new WeeklyReportAction();
        String id = "0123456789abcdef0123abcdef123456";
        action.setJobId(id);
        String message = "Report navigation failed: 403 /dashboard/argus/report/weekly";
        var pending = JsonNodeFactory.instance.objectNode().put("status", "IN_PROGRESS");
        var failed = JsonNodeFactory.instance.objectNode().put("status", "FAILED").put("message", message);
        try (MockedStatic<ApiRequest> client = mockStatic(ApiRequest.class);
             MockedStatic<WeeklyReportLog> logs = mockStatic(WeeklyReportLog.class)) {
            client.when(() -> ApiRequest.postRequest(anyMap(), anyString(), anyString())).thenReturn(pending, failed);
            logs.when(() -> WeeklyReportLog.printerFailure(failed)).thenCallRealMethod();
            assertEquals("SUCCESS", action.downloadWeeklyReportPdf());
            logs.verifyNoInteractions();
            assertEquals("SUCCESS", action.downloadWeeklyReportPdf());
            assertEquals("FAILED", action.getStatus());
            assertEquals(message, action.getError());
            logs.verify(() -> WeeklyReportLog.job(eq(id), eq("MANUAL"), eq("POLL"), eq("FAILED"),
                    anyLong(), eq("NAVIGATION_403")));
        }
    }

    @Test
    public void onlyRandomJobIdsCanBePolled() {
        WeeklyReportAction action = new WeeklyReportAction();
        action.setJobId("6b114715e0db086fdf163754");   // an ObjectId: guessable, not one we hand out
        assertEquals("ERROR", action.downloadWeeklyReportPdf());
        assertNull(action.getPdf());
    }

    @Test
    public void onlyLastWeekCanBeDownloaded() {
        // Friday Dec 4, 2026 10:00 UTC -> Mon Nov 23 .. Sun Nov 29
        assertEquals(LocalDate.of(2026, 11, 23), WeeklyReportAction.lastWeek(1796378400));
        // Monday Nov 30, 00:00 UTC -> the week that ended a second ago
        int mondayMidnight = 1795996800;
        assertEquals(LocalDate.of(2026, 11, 23), WeeklyReportAction.lastWeek(mondayMidnight));
        // Sunday Nov 29, 23:59:59 UTC -> that week has not ended yet, so the one before
        assertEquals(LocalDate.of(2026, 11, 16), WeeklyReportAction.lastWeek(mondayMidnight - 1));
    }

    @Test
    public void apiSecurityRequiresItsOwnAdminRoleForSubmitAndPoll() {
        Context.contextSource.set(CONTEXT_SOURCE.API);
        WeeklyReportAction action = new WeeklyReportAction();
        User user = new User();
        action.setSession(Collections.singletonMap("user", user));
        try (MockedStatic<RBACDao> roles = mockStatic(RBACDao.class);
             MockedStatic<ApiRequest> client = mockStatic(ApiRequest.class)) {
            roles.when(() -> RBACDao.getCurrentRoleForUser(user.getId(), 1_000_000)).thenReturn(RBAC.Role.MEMBER);
            assertEquals("ERROR", action.downloadWeeklyReportPdf());
            action.setJobId("0123456789abcdef0123abcdef123456");
            assertEquals("ERROR", action.downloadWeeklyReportPdf());
            client.verifyNoInteractions();
        }
    }

    @Test
    public void apiAdminCanPollTheSameCompletedJob() {
        Context.contextSource.set(CONTEXT_SOURCE.API);
        WeeklyReportAction action = new WeeklyReportAction();
        User user = new User();
        action.setSession(Collections.singletonMap("user", user));
        action.setJobId("0123456789abcdef0123abcdef123456");
        try (MockedStatic<RBACDao> roles = mockStatic(RBACDao.class);
             MockedStatic<ApiRequest> client = mockStatic(ApiRequest.class)) {
            roles.when(() -> RBACDao.getCurrentRoleForUser(user.getId(), 1_000_000)).thenReturn(RBAC.Role.ADMIN);
            client.when(() -> ApiRequest.postRequest(anyMap(), anyString(), anyString())).thenReturn(
                    JsonNodeFactory.instance.objectNode().put("status", "COMPLETED").put("base64PDF", "JVBERg=="));
            assertEquals("SUCCESS", action.downloadWeeklyReportPdf());
            assertEquals("COMPLETED", action.getStatus());
            assertEquals("JVBERg==", action.getPdf());
        }
    }

    @Test
    public void dashboardsWithoutAWeeklyReportAreRefused() {
        Context.contextSource.set(CONTEXT_SOURCE.ENDPOINT);
        WeeklyReportAction action = new WeeklyReportAction();
        assertEquals("ERROR", action.downloadWeeklyReportPdf());
    }
}
