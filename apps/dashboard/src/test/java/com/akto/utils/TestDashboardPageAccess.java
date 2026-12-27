package com.akto.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyBoolean;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
import com.akto.dao.audit_logs.ApiAuditLogsDao;
import com.akto.dto.audit_logs.ApiAuditLogs;
import com.akto.dto.audit_logs.Operation;
import com.akto.dto.audit_logs.Resource;
import com.akto.interceptor.RoleAccessInterceptor;
import com.akto.dao.RBACDao;
import com.akto.dao.context.Context;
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
    private final Map<String, String> overrides = new HashMap<>();

    @Before
    public void setup() {
        new TestRoleAssignment().setup();
        overrides.put(Feature.TRACES_PAGE.name(), "READ");
        overrides.put(Feature.API_TOKENS.name(), "NO_ACCESS");
    }

    private RoleAction editor() {
        RoleAction action = new RoleAction();
        action.setSession(TestAccessChanges.session(TestRoleAssignment.ADMIN));
        action.setRoleName(NAME);
        action.setBaseRole("MEMBER");
        action.setApiCollectionIds(Collections.emptyList());
        action.setPermissionOverrides(overrides);
        return action;
    }

    @Test
    public void traceReadAddsToBaseRoleAndCanBeRemovedIndependently() {
        assertEquals("SUCCESS", editor().createCustomRole());
        assertTrue(RoleAssignment.canAssign(TestRoleAssignment.ADMIN, ACCOUNT_ID, "API", NAME));
        assertFalse(RoleAssignment.canAssign(TestRoleAssignment.MEMBER, ACCOUNT_ID, "API", NAME));
        for (Feature feature : Feature.values()) {
            ReadWriteAccess expected = feature == Feature.TRACES_PAGE ? ReadWriteAccess.READ
                    : feature == Feature.API_TOKENS ? ReadWriteAccess.NO_ACCESS
                    : Role.MEMBER.getReadWriteAccessForFeature(feature);
            assertEquals(feature.name(), expected, RBACDao.accessFor(NAME, feature, false));
        }
        overrides.remove("TRACES_PAGE");
        assertEquals("SUCCESS", editor().updateCustomRole());
        assertEquals(ReadWriteAccess.NO_ACCESS, RBACDao.accessFor(NAME, Feature.TRACES_PAGE, false));
        assertEquals(ReadWriteAccess.NO_ACCESS, RBACDao.accessFor(NAME, Feature.API_TOKENS, false));
    }

    @Test
    public void traceGrantIsReadOnlyAndWorksWithGuest() {
        overrides.put("TRACES_PAGE", "READ_WRITE");
        assertEquals("ERROR", editor().createCustomRole());
        overrides.put("TRACES_PAGE", "READ");
        RoleAction guest = editor();
        guest.setBaseRole("GUEST");
        assertEquals("SUCCESS", guest.createCustomRole());
        assertEquals(ReadWriteAccess.READ, RBACDao.accessFor(NAME, Feature.TRACES_PAGE, false));
        assertEquals(ReadWriteAccess.NO_ACCESS, RBACDao.accessFor(NAME, Feature.SAMPLE_DATA, false));
    }

    @Test
    public void onlyLicensedProductRolesCanRevealTraceContent() throws Exception {
        assertEquals("SUCCESS", editor().createCustomRole());
        TestAccessChanges.setMapping(USER, Map.of("AGENTIC", NAME, "ENDPOINT", NAME, "API", NAME), null);
        Map<String, String[]> checks = TestUserPermissions.roleChecksFromStruts();
        try (MockedStatic<DashboardMode> mode = mockStatic(DashboardMode.class);
             MockedStatic<UsageMetricCalculator> usage = mockStatic(UsageMetricCalculator.class)) {
            mode.when(DashboardMode::isMetered).thenReturn(true);
            for (boolean paid : new boolean[]{true, false}) {
                usage.when(() -> UsageMetricCalculator.isRbacFeatureAvailable(ACCOUNT_ID)).thenReturn(paid);
                for (CONTEXT_SOURCE context : new CONTEXT_SOURCE[]{CONTEXT_SOURCE.AGENTIC, CONTEXT_SOURCE.ENDPOINT, CONTEXT_SOURCE.API}) {
                    Context.contextSource.set(context);
                    boolean granted = paid && context != CONTEXT_SOURCE.API;
                    List<String> denied = UserPermissionsAction.deniedActions(checks, TestRoleAssignment.user(USER), ACCOUNT_ID);
                    assertEquals(!granted, denied.contains("api/fetchLLMTraceDetail"));
                    assertEquals(!granted, denied.contains("api/fetchLLMMessages"));
                    assertTrue(denied.contains("api/createCustomRole"));
                    assertEquals(RoleAccessInterceptor.ROLE_DENIED_MESSAGE, RoleAccessInterceptor.accessError(
                            "TRACES_PAGE", "READ_WRITE", null, null, TestRoleAssignment.user(USER), ACCOUNT_ID, Role.MEMBER));
                    assertEquals(granted ? "READ" : "NO_ACCESS", UserPermissionsAction.featureAccess(
                            TestRoleAssignment.user(USER), ACCOUNT_ID).get("TRACES_PAGE"));
                    if (paid) {
                        assertTrue(denied.contains("api/fetchSuspectSampleData"));
                        assertFalse(denied.contains("api/getAllCollectionsBasic"));
                    }
                }
            }
        } finally {
            Context.contextSource.set(CONTEXT_SOURCE.API);
        }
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
        String[] check = TestUserPermissions.roleChecksFromStruts().get("api/fetchLLMTraceDetail");
        interceptor.setFeatureLabel(check[0]);
        interceptor.setAccessType(check[1]);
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
        overrides.remove("TRACES_PAGE");
        assertEquals("SUCCESS", editor().updateCustomRole());
        assertEquals("FORBIDDEN", interceptor.intercept(invocation));
    }

    @Test
    public void revealIsAuditedAndRevocationTakesEffect() throws Exception {
        assertEquals("SUCCESS", editor().createCustomRole());
        TestAccessChanges.setMapping(USER, Collections.singletonMap("AGENTIC", NAME), null);
        Context.contextSource.set(CONTEXT_SOURCE.AGENTIC);
        HttpServletRequest request = mock(HttpServletRequest.class);
        try (MockedStatic<DashboardMode> mode = mockStatic(DashboardMode.class);
             MockedStatic<UsageMetricCalculator> usage = mockStatic(UsageMetricCalculator.class)) {
            mode.when(DashboardMode::isMetered).thenReturn(true);
            usage.when(() -> UsageMetricCalculator.isRbacFeatureAvailable(ACCOUNT_ID)).thenReturn(true);
            ActionContext.of().withServletRequest(request).bind();
            checkAuditedTraceRead(request);
        } finally {
            ActionContext.clear();
            Context.contextSource.set(CONTEXT_SOURCE.API);
        }
    }
}
