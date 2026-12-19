package com.akto.listener;

import com.akto.utils.crons.PlanAccountFilter;
import org.junit.Test;

import static org.mockito.Mockito.*;

public class StartupSweepTest {
    @Test
    public void dailyCleanupUsesFilteredSelection() {
        PlanAccountFilter filter = mock(PlanAccountFilter.class);
        InitializerListener.runCleanupSweep(filter);
        verify(filter).executeTaskSafely(any(), eq("trim-capped-collections"));
        verifyNoMoreInteractions(filter);
    }

    @Test
    public void startupUsesSharedAccountSelection() {
        PlanAccountFilter filter = mock(PlanAccountFilter.class);
        RuntimeListener.initializeAccounts(filter);
        new InitializerListener().initializeAccounts(filter);
        verify(filter).executeTask(any(), eq("runtime-listner-task"));
        verify(filter).executeTask(any(), eq("context-initializer-secondary"));
        verifyNoMoreInteractions(filter);
    }
}
