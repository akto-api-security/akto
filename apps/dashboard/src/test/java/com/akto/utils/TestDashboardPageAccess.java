package com.akto.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyBoolean;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import javax.servlet.http.HttpServletRequest;

import com.opensymphony.xwork2.ActionContext;
import com.opensymphony.xwork2.ActionInvocation;
import com.opensymphony.xwork2.ActionProxy;
import com.opensymphony.xwork2.config.entities.ActionConfig;
import com.mongodb.client.model.Filters;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;

import com.akto.MongoBasedTest;
import com.akto.action.RoleAction;
import com.akto.action.UserPermissionsAction;
import com.akto.action.monitoring.LLMObservabilityAction;
import com.akto.dao.CustomRoleDao;
import com.akto.dao.audit_logs.ApiAuditLogsDao;
import com.akto.dto.audit_logs.ApiAuditLogs;
import com.akto.dto.audit_logs.Operation;
import com.akto.dto.audit_logs.Resource;
import com.akto.interceptor.RoleAccessInterceptor;
import com.akto.dao.RBACDao;
import com.akto.dao.context.Context;
import com.akto.dto.CustomRole;
import com.akto.dto.RBAC.Role;
import com.akto.dto.rbac.RbacEnums.Feature;
import com.akto.dto.rbac.RbacEnums.ReadWriteAccess;
import com.akto.usage.UsageMetricCalculator;
import com.akto.utils.search.SearchClient;
import com.akto.utils.search.SearchClientFactory;
import com.akto.util.DashboardMode;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;

public class TestDashboardPageAccess extends MongoBasedTest {
    private static final String NAME = "AI_OBSERVERS";
    private static final int USER = TestRoleAssignment.GUEST;
    private final Map<String, String> pages = new HashMap<>();

    @Before
    public void setup() {
        new TestRoleAssignment().setup();
        pages.put(Feature.TRACES_PAGE.name(), "READ");
        pages.put(Feature.GUARDRAIL_ACTIVITY_PAGE.name(), "READ");
    }

    private RoleAction editor() {
        RoleAction action = new RoleAction();
        action.setSession(TestAccessChanges.session(TestRoleAssignment.ADMIN));
        action.setRoleName(NAME);
        action.setBaseRole("GUEST");
        action.setApiCollectionIds(Collections.emptyList());
        action.setPermissionOverrides(pages);
        return action;
    }

    @Test
    public void selectedPagesAreExplicitAndReadOnly() {
        RoleAction elevated = editor();
        elevated.setBaseRole("ADMIN");
        assertEquals("ERROR", elevated.createCustomRole());
        pages.put("API_TOKENS", "READ");
        assertEquals("ERROR", editor().createCustomRole());
        pages.remove("API_TOKENS");
        pages.put("TRACES_PAGE", "READ_WRITE");
        assertEquals("ERROR", editor().createCustomRole());
        pages.put("TRACES_PAGE", "NO_ACCESS");
        assertEquals("ERROR", editor().createCustomRole());
        assertNull(DashboardPageAccess.actionsFor(null, CONTEXT_SOURCE.AGENTIC, true));
        assertNull(DashboardPageAccess.actionsFor(CustomRoleDao.instance.findRoleByName("TEAM_A_USER"), CONTEXT_SOURCE.AGENTIC, true));
    }

    @Test
    public void roleEditsReplaceThePageListWithoutGrantingGuestOrAdminFeatures() {
        assertEquals("SUCCESS", editor().createCustomRole());
        assertTrue(RoleAssignment.canAssign(TestRoleAssignment.ADMIN, ACCOUNT_ID, "API", NAME));
        assertFalse(RoleAssignment.canAssign(TestRoleAssignment.MEMBER, ACCOUNT_ID, "API", NAME));
        assertEquals("SUCCESS", TestRoleAssignment.updateRole(TestRoleAssignment.ADMIN, USER, NAME));
        assertEquals(Role.GUEST, RBACDao.getCurrentRoleForUser(USER, ACCOUNT_ID));
        for (Feature f : Feature.values()) {
            assertEquals(f.name(), f.isViewerPage() ? ReadWriteAccess.READ : ReadWriteAccess.NO_ACCESS,
                    RBACDao.accessFor(NAME, f, false));
        }
        pages.remove("GUARDRAIL_ACTIVITY_PAGE");
        assertEquals("SUCCESS", editor().updateCustomRole());
        Set<String> traces = actions(CONTEXT_SOURCE.AGENTIC, true);
        assertTrue(traces.contains("api/fetchLLMTraceDetail"));
        assertFalse(traces.contains("api/fetchSuspectSampleData"));
        pages.clear();
        pages.put("GUARDRAIL_ACTIVITY_PAGE", "READ");
        assertEquals("SUCCESS", editor().updateCustomRole());
        Set<String> activity = actions(CONTEXT_SOURCE.AGENTIC, true);
        assertTrue(activity.contains("api/fetchGuardrailActivityDetail"));
        assertFalse(activity.contains("api/fetchLLMMessages"));
    }

    private Set<String> actions(CONTEXT_SOURCE product, boolean licensed) {
        CustomRole role = CustomRoleDao.instance.findRoleByName(NAME);
        return DashboardPageAccess.actionsFor(role, product, licensed);
    }

    @Test
    public void restrictDataToTheCurrentProductAndSubscription() {
        assertEquals("SUCCESS", editor().createCustomRole());
        Set<String> argus = actions(CONTEXT_SOURCE.AGENTIC, true);
        Set<String> atlas = actions(CONTEXT_SOURCE.ENDPOINT, true);
        assertTrue(argus.contains("api/fetchArgusStats"));
        assertFalse(argus.contains("api/fetchLLMSessionStats"));
        assertFalse(argus.contains("api/fetchLLMPromptFilters"));
        assertTrue(atlas.contains("api/fetchLLMPromptFilters"));
        assertFalse(atlas.contains("api/fetchArgusStats"));
        assertTrue(atlas.contains("api/fetchLLMSessionStats"));
        assertEquals(actions(CONTEXT_SOURCE.API, true), actions(CONTEXT_SOURCE.AGENTIC, false));
        assertFalse(actions(CONTEXT_SOURCE.API, true).contains("api/fetchLLMSessions"));
    }

    private void checkAuditedTraceRead(HttpServletRequest request) throws Exception {
        when(request.getRemoteAddr()).thenReturn("127.0.0.1");
        when(request.getRequestURI()).thenReturn("/api/fetchLLMTraceDetail");
        LLMObservabilityAction action = new LLMObservabilityAction();
        action.setTraceId("viewer-test");
        action.setSession(TestAccessChanges.session(USER));
        ActionInvocation invocation = mock(ActionInvocation.class);
        ActionProxy proxy = mock(ActionProxy.class);
        ActionConfig config = mock(ActionConfig.class);
        when(invocation.getInvocationContext()).thenReturn(ActionContext.getContext().withSession(action.getSession()));
        when(invocation.getProxy()).thenReturn(proxy);
        when(invocation.getAction()).thenReturn(action);
        when(invocation.invoke()).thenAnswer(call -> action.fetchTraceDetail());
        when(proxy.getActionName()).thenReturn("api/fetchLLMTraceDetail");
        when(proxy.getConfig()).thenReturn(config);
        when(config.getClassName()).thenReturn(LLMObservabilityAction.class.getName());
        when(proxy.getMethod()).thenReturn("fetchTraceDetail");
        RoleAccessInterceptor interceptor = new RoleAccessInterceptor();
        interceptor.setFeatureLabel("ADMIN_ACTIONS");
        interceptor.setAccessType("READ_WRITE");
        try (MockedStatic<SearchClientFactory> factory = mockStatic(SearchClientFactory.class)) {
            SearchClient client = mock(SearchClient.class);
            factory.when(SearchClientFactory::instance).thenReturn(client);
            when(client.isConfigured()).thenReturn(true);
            when(client.searchPrompts(anyInt(), anyLong(), anyLong(), anyInt(), anyInt(), any(), anyBoolean(),
                    any(), any(), any(), any(), anyBoolean())).thenAnswer(call -> {
                Map<String, Object> row = new HashMap<>();
                row.put("traceId", "viewer-test");
                if (call.<Boolean>getArgument(11)) {
                    row.put("queryPayload", "sensitive prompt");
                    row.put("responsePayload", "sensitive response");
                }
                return new SearchClient.SearchResult(Collections.singletonList(row), 1);
            });
            when(client.fetchTraceDetail(ACCOUNT_ID, "viewer-test", false)).thenReturn(
                    Collections.singletonList(Map.of("queryPayload", "sensitive prompt", "responsePayload", "sensitive response")));
            assertEquals("SUCCESS", action.searchPrompts());
            assertEquals(Collections.singletonMap("traceId", "viewer-test"), action.getPrompts().get(0));
            when(client.fetchSessions(anyInt(), anyLong(), anyLong(), any(), any(), any(), anyInt(), any(), anyBoolean()))
                    .thenReturn(new SearchClient.SessionsResult(Collections.emptyList(), null, 0));
            when(client.fetchSessionsAndTraces(anyInt(), anyLong(), anyLong(), any(), any(), any(), anyInt(), anyInt(), anyBoolean()))
                    .thenReturn(new SearchClient.UnifiedResult(Collections.emptyList(), 0));
            when(client.fetchArgusStats(anyInt(), anyLong(), anyLong(), any(), any(), anyBoolean()))
                    .thenReturn(mock(SearchClient.ArgusStats.class));
            action.fetchSessions();
            action.fetchSessionsAndTraces();
            action.fetchArgusStats();
            verify(client).fetchSessions(anyInt(), anyLong(), anyLong(), any(), any(), any(), anyInt(), any(), eq(false));
            verify(client).fetchSessionsAndTraces(anyInt(), anyLong(), anyLong(), any(), any(), any(), anyInt(), anyInt(), eq(false));
            verify(client).fetchArgusStats(anyInt(), anyLong(), anyLong(), any(), any(), eq(false));
            assertNull(ApiAuditLogsDao.instance.findOne(Filters.eq("metadata.traceId", "viewer-test")));
            assertEquals("SUCCESS", interceptor.intercept(invocation));
            assertEquals("sensitive prompt", action.getSpans().get(0).get("queryPayload"));
            assertEquals("sensitive response", action.getSpans().get(0).get("responsePayload"));
        }
        ApiAuditLogs record = ApiAuditLogsDao.instance.findOne(Filters.eq("metadata.traceId", "viewer-test"));
        assertEquals(Resource.TRACES_CONTENT, record.getResource());
        assertEquals(Operation.READ, record.getOperation());
        when(proxy.getActionName()).thenReturn("api/createCustomRole");
        assertEquals("FORBIDDEN", interceptor.intercept(invocation));
    }

    @Test
    public void requestFilterAndDashboardUseTheSameAllowedActions() throws Exception {
        assertEquals("SUCCESS", editor().createCustomRole());
        TestAccessChanges.setMapping(USER, Collections.singletonMap("AGENTIC", NAME), null);
        Context.contextSource.set(CONTEXT_SOURCE.AGENTIC);
        HttpServletRequest request = mock(HttpServletRequest.class);
        Map<String, Object> attributes = new HashMap<>();
        doAnswer(call -> attributes.put(call.getArgument(0), call.getArgument(1)))
                .when(request).setAttribute(anyString(), any());
        when(request.getAttribute(anyString())).thenAnswer(call -> attributes.get(call.getArgument(0)));
        try (MockedStatic<DashboardMode> mode = mockStatic(DashboardMode.class);
             MockedStatic<UsageMetricCalculator> usage = mockStatic(UsageMetricCalculator.class)) {
            mode.when(DashboardMode::isMetered).thenReturn(true);
            usage.when(() -> UsageMetricCalculator.isRbacFeatureAvailable(ACCOUNT_ID)).thenReturn(true);
            ActionContext.of().withServletRequest(request).bind();
            for (String action : new String[]{"fetchLLMSessions", "fetchLLMMessages", "fetchLLMTraceDetail",
                    "fetchSuspectSampleData", "fetchGuardrailActivityDetail", "fetchAggregateMaliciousRequests", "fetchUserPermissions"}) {
                when(request.getRequestURI()).thenReturn("/api/" + action);
                assertTrue(action, DashboardPageAccess.allowRequest(request, USER, ACCOUNT_ID));
            }
            UserPermissionsAction permissions = new UserPermissionsAction();
            permissions.setSession(TestAccessChanges.session(USER));
            assertEquals("SUCCESS", permissions.fetchUserPermissions());
            assertEquals(actions(CONTEXT_SOURCE.AGENTIC, true), permissions.getAllowedActions());
            assertEquals("READ", permissions.getFeatureAccess().get("TRACES_PAGE"));
            assertEquals("NO_ACCESS", permissions.getFeatureAccess().get("ADMIN_ACTIONS"));
            checkAuditedTraceRead(request);
            for (String action : new String[]{"createGuardrailPolicy", "fetchGuardrailPolicies", "deleteGuardrailPolicies",
                    "approveServerForPolicy", "updateMaliciousEventStatus", "deleteMaliciousEvents", "getAllCollectionsBasic",
                    "createCustomRole", "fetchAccountConfig", "createNewTeam", "unknownAction"}) {
                when(request.getRequestURI()).thenReturn("/api/" + action);
                assertFalse(action, DashboardPageAccess.allowRequest(request, USER, ACCOUNT_ID));
            }
        } finally {
            ActionContext.clear();
            Context.contextSource.set(CONTEXT_SOURCE.API);
        }
    }
}
