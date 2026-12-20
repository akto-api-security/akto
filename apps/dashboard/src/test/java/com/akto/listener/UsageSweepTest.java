package com.akto.listener;

import com.akto.dao.context.Context;
import com.akto.dto.Account;
import com.akto.usage.UsageMetricHandler;
import com.akto.utils.crons.PlanAccountFilter;
import com.mongodb.client.model.Filters;
import org.bson.conversions.Bson;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.utils.jobs.DeactivateCollections;
import org.junit.Test;
import org.mockito.MockedStatic;

import java.util.function.Consumer;

import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.*;

public class UsageSweepTest {
    @Test
    public void accountLookupFailureReleasesSweepGuardForNextRun() {
        PlanAccountFilter tasks = mock(PlanAccountFilter.class);
        Bson plans = Filters.eq("planType", "Trial");
        when(tasks.organizationFilter()).thenReturn(plans);
        doThrow(new IllegalStateException("account lookup failed")).doReturn(true)
                .when(tasks).executeTask(any(), eq("usage-scheduler"));
        try (MockedStatic<DeactivateCollections> cleanup = mockStatic(DeactivateCollections.class)) {
            InitializerListener.runUsageSweep(tasks);
            cleanup.verifyNoInteractions();
            InitializerListener.runUsageSweep(tasks);
            verify(tasks, times(2)).executeTask(any(), eq("usage-scheduler"));
            cleanup.verify(() -> DeactivateCollections.deactivateCollectionsJob(plans));
        }
    }

    @Test
    public void emptyPlanSelectionSkipsDeactivation() {
        PlanAccountFilter filter = mock(PlanAccountFilter.class);
        try (MockedStatic<DeactivateCollections> cleanup = mockStatic(DeactivateCollections.class)) {
            InitializerListener.runUsageSweep(filter);
            verify(filter).executeTask(any(), eq("usage-scheduler"));
            cleanup.verifyNoInteractions();
        }
    }

    @Test
    public void missingUsageSkipsComparisonAndContinuesWithCleanContext() {
        PlanAccountFilter tasks = mock(PlanAccountFilter.class);
        Bson plans = Filters.eq("planType", "Trial");
        when(tasks.organizationFilter()).thenReturn(plans);
        Integer oldUser = Context.userId.get();
        CONTEXT_SOURCE oldSource = Context.contextSource.get();
        doAnswer(call -> {
            Consumer<Account> visit = call.getArgument(0);
            for (int id : new int[]{42, 43}) {
                Context.userId.set(7);
                Context.contextSource.set(CONTEXT_SOURCE.API);
                visit.accept(new Account(id, "test"));
                assertNull(Context.userId.get());
                assertNull(Context.contextSource.get());
            }
            return true;
        }).when(tasks).executeTask(any(), eq("usage-scheduler"));
        try (MockedStatic<DeactivateCollections> cleanup = mockStatic(DeactivateCollections.class);
             MockedStatic<UsageMetricHandler> handler = mockStatic(UsageMetricHandler.class)) {
            InitializerListener.runUsageSweep(tasks);
            handler.verify(() -> UsageMetricHandler.calcAndSyncScheduledUsage(eq(42), any()));
            handler.verify(() -> UsageMetricHandler.calcAndSyncScheduledUsage(eq(43), any()));
            cleanup.verify(() -> DeactivateCollections.deactivateCollectionsJob(plans));
        } finally {
            Context.userId.set(oldUser);
            Context.contextSource.set(oldSource);
        }
    }
}
