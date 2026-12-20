package com.akto.listener;

import com.akto.utils.crons.PlanAccountFilter;
import org.junit.Test;

import static org.mockito.Mockito.*;

public class StartupSweepTest {
    @Test
    public void runtimeUsesSharedSelection() {
        PlanAccountFilter filter = mock(PlanAccountFilter.class);
        RuntimeListener.initializeAccounts(filter);
        verify(filter).executeTask(any(), eq("runtime-listner-task"));
        verifyNoMoreInteractions(filter);
    }

    @Test
    public void queryParamBackfillUsesSharedSelection() {
        PlanAccountFilter filter = mock(PlanAccountFilter.class);
        InitializerListener.backfillQueryParams(filter);
        verify(filter).executeTask(any(), eq("backfill-query-params"));
        verifyNoMoreInteractions(filter);
    }
}
