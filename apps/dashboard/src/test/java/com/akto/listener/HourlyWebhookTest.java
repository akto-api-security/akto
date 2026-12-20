package com.akto.listener;

import com.akto.dao.notifications.CustomWebhooksDao;
import com.akto.dto.notifications.CustomWebhook;
import com.akto.notifications.SensitiveDataThresholdAlerts;
import com.akto.utils.crons.PlanAccountFilter;
import com.mongodb.client.model.Filters;
import org.bson.conversions.Bson;
import org.junit.Test;
import org.mockito.MockedStatic;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.fail;
import static org.mockito.Mockito.*;

public class HourlyWebhookTest {
    private final CustomWebhooksDao dao = mock(CustomWebhooksDao.class);
    private final Bson active = Filters.eq("activeStatus", "ACTIVE");

    @Test
    public void notificationSweepsDelegateAccountSelectionToPlanFilter() {
        PlanAccountFilter filter = mock(PlanAccountFilter.class);
        InitializerListener.runWebhookSweep(filter);
        verify(filter).executeTaskSafely(any(), eq("webhook-sender"));
        InitializerListener.runTrafficAlertSweep(filter);
        verify(filter).executeTaskSafely(any(), eq("traffic-alerts-scheduler"));
        verifyNoMoreInteractions(filter);
    }

    @Test
    public void emptyAccountReusesEmptySnapshotWithoutAnotherRead() {
        when(dao.findAll(active)).thenReturn(Collections.emptyList());
        try (MockedStatic<SensitiveDataThresholdAlerts> alerts = mockStatic(SensitiveDataThresholdAlerts.class)) {
            InitializerListener.runHourlyWebhooks(dao, hook -> fail("unexpected delivery"));
            verify(dao).findAll(active);
            verifyNoMoreInteractions(dao);
            alerts.verify(() -> SensitiveDataThresholdAlerts.run(Collections.emptyList()));
            alerts.verifyNoMoreInteractions();
        }
    }

    @Test
    public void deliveryFailureStillUsesSharedSnapshotForThresholds() {
        List<CustomWebhook> hooks = Arrays.asList(new CustomWebhook(), new CustomWebhook());
        when(dao.findAll(active)).thenReturn(hooks);
        try (MockedStatic<SensitiveDataThresholdAlerts> alerts = mockStatic(SensitiveDataThresholdAlerts.class)) {
            InitializerListener.runHourlyWebhooks(dao, hook -> { throw new IllegalStateException("delivery failed"); });
            verify(dao).findAll(active);
            verifyNoMoreInteractions(dao);
            alerts.verify(() -> SensitiveDataThresholdAlerts.run(same(hooks)));
            alerts.verifyNoMoreInteractions();
        }
    }

    @Test
    public void failedSharedReadKeepsIndependentThresholdCheckForThisAccount() {
        when(dao.findAll(active)).thenThrow(new IllegalStateException("read failed"));
        try (MockedStatic<SensitiveDataThresholdAlerts> alerts = mockStatic(SensitiveDataThresholdAlerts.class)) {
            InitializerListener.runHourlyWebhooks(dao, hook -> fail("unexpected delivery"));
            alerts.verify(SensitiveDataThresholdAlerts::run);
            alerts.verifyNoMoreInteractions();
        }
    }
}
