package com.akto.listener;

import com.akto.dto.notifications.SlackWebhook;
import com.akto.utils.crons.PlanAccountFilter;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.*;

public class DailySummaryTest {
    @Test
    public void sweepUsesSharedPlanSelection() {
        PlanAccountFilter filter = mock(PlanAccountFilter.class);
        InitializerListener.runDailySummarySweep(filter);
        verify(filter).executeTaskSafely(any(), eq("setUpDailyScheduler"));
        verifyNoMoreInteractions(filter);
    }

    @Test
    public void zeroFrequencyDefaultsToOneDay() {
        SlackWebhook webhook = new SlackWebhook();
        webhook.setLastSentTimestamp(100);
        assertFalse(InitializerListener.isDailySummaryDue(webhook, 100 + 86399));
        assertTrue(InitializerListener.isDailySummaryDue(webhook, 100 + 86400));
    }

    @Test
    public void respectsConfiguredFrequencyAndOverdueSummaries() {
        SlackWebhook webhook = new SlackWebhook();
        webhook.setLastSentTimestamp(100);
        webhook.setFrequencyInSeconds(7200);
        assertFalse(InitializerListener.isDailySummaryDue(webhook, 7299));
        assertTrue(InitializerListener.isDailySummaryDue(webhook, 7300));
        assertTrue(InitializerListener.isDailySummaryDue(webhook, 30000));
    }
}
