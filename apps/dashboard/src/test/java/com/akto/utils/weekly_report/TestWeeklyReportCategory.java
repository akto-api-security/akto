package com.akto.utils.weekly_report;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockStatic;

import org.junit.Test;
import org.mockito.MockedStatic;

import com.akto.billing.UsageMetricUtils;
import com.akto.dto.billing.FeatureAccess;
import com.akto.util.DashboardMode;

public class TestWeeklyReportCategory {

    private static final int ACCOUNT = 1_000_000;

    @Test
    public void saasDoesNotBypassWhenWeeklyReportFlagIsOff() {
        try (MockedStatic<DashboardMode> mode = mockStatic(DashboardMode.class);
             MockedStatic<UsageMetricUtils> grants = mockStatic(UsageMetricUtils.class)) {
            mode.when(DashboardMode::isLocalDeployment).thenReturn(true);
            mode.when(DashboardMode::isSaasDeployment).thenReturn(true);
            grants.when(() -> UsageMetricUtils.getFeatureAccessSaas(eq(ACCOUNT), anyString()))
                    .thenReturn(FeatureAccess.noAccess);
            assertFalse(WeeklyReportCategory.ENDPOINT.isEnabledFor(ACCOUNT));
            assertFalse(WeeklyReportCategory.ENDPOINT.isScheduledFor(ACCOUNT, "true"));
            assertFalse(WeeklyReportCategory.AGENTIC.isEnabledFor(ACCOUNT));
            assertFalse(WeeklyReportCategory.AGENTIC.isScheduledFor(ACCOUNT, "true"));
        }
    }

    @Test
    public void saasRequiresBothProductAndWeeklyReportFlags() {
        try (MockedStatic<DashboardMode> mode = mockStatic(DashboardMode.class);
             MockedStatic<UsageMetricUtils> grants = mockStatic(UsageMetricUtils.class)) {
            mode.when(DashboardMode::isLocalDeployment).thenReturn(true);
            mode.when(DashboardMode::isSaasDeployment).thenReturn(true);
            grants.when(() -> UsageMetricUtils.getFeatureAccessSaas(anyInt(), anyString()))
                    .thenReturn(FeatureAccess.noAccess);
            grants.when(() -> UsageMetricUtils.getFeatureAccessSaas(ACCOUNT, UsageMetricUtils.FEATURE_ENDPOINT_SECURITY))
                    .thenReturn(FeatureAccess.fullAccess);
            grants.when(() -> UsageMetricUtils.getFeatureAccessSaas(ACCOUNT, WeeklyReportCategory.WEEKLY_REPORT_FEATURE))
                    .thenReturn(FeatureAccess.fullAccess);
            assertTrue(WeeklyReportCategory.ENDPOINT.isEnabledFor(ACCOUNT));
            assertTrue(WeeklyReportCategory.ENDPOINT.isScheduledFor(ACCOUNT, null));
            assertFalse(WeeklyReportCategory.AGENTIC.isEnabledFor(ACCOUNT));
        }
    }

    @Test
    public void localDevEnablesViewWithoutStigg() {
        try (MockedStatic<DashboardMode> mode = mockStatic(DashboardMode.class);
             MockedStatic<UsageMetricUtils> grants = mockStatic(UsageMetricUtils.class)) {
            mode.when(DashboardMode::isLocalDeployment).thenReturn(true);
            mode.when(DashboardMode::isSaasDeployment).thenReturn(false);
            grants.when(() -> UsageMetricUtils.getFeatureAccessSaas(anyInt(), anyString()))
                    .thenReturn(FeatureAccess.noAccess);
            assertTrue(WeeklyReportCategory.ENDPOINT.isEnabledFor(ACCOUNT));
            assertTrue(WeeklyReportCategory.AGENTIC.isEnabledFor(ACCOUNT));
        }
    }

    @Test
    public void localCronNeedsTheEnvOptIn() {
        try (MockedStatic<DashboardMode> mode = mockStatic(DashboardMode.class);
             MockedStatic<UsageMetricUtils> grants = mockStatic(UsageMetricUtils.class)) {
            mode.when(DashboardMode::isLocalDeployment).thenReturn(true);
            mode.when(DashboardMode::isSaasDeployment).thenReturn(false);
            grants.when(() -> UsageMetricUtils.getFeatureAccessSaas(anyInt(), anyString()))
                    .thenReturn(FeatureAccess.noAccess);
            assertFalse(WeeklyReportCategory.ENDPOINT.isScheduledFor(ACCOUNT, null));
            assertFalse(WeeklyReportCategory.ENDPOINT.isScheduledFor(ACCOUNT, "false"));
            assertTrue(WeeklyReportCategory.ENDPOINT.isScheduledFor(ACCOUNT, "true"));
            assertTrue(WeeklyReportCategory.ENDPOINT.isScheduledFor(ACCOUNT, "TRUE"));
        }
    }
}
