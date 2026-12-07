package com.akto.interceptor;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.akto.action.traffic_metrics.TrafficAlertsAction;

public class TestRoleAccessActionErrors {

    @Test
    public void trafficAlertsCanReceiveAccessErrors() {
        TrafficAlertsAction action = new TrafficAlertsAction();
        RoleAccessInterceptor.addActionError(action, "Access denied");
        assertTrue(action.getActionErrors().contains("Access denied"));
    }

    @Test
    public void plainActionsDoNotThrowWhileReportingAccessErrors() {
        // A ClassCastException here would send a denial into the report-only fallback.
        RoleAccessInterceptor.addActionError(new Object(), "Access denied");
    }
}
