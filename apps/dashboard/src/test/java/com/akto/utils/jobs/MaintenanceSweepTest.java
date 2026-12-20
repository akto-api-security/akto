package com.akto.utils.jobs;

import com.akto.utils.crons.PlanAccountFilter;
import org.junit.Test;

import static org.mockito.Mockito.*;

public class MaintenanceSweepTest {
    @Test
    public void moduleIndexChecksUseSelectedAccounts() {
        PlanAccountFilter filter = mock(PlanAccountFilter.class);
        ModuleInfoCleanupJob.runSweep(filter);
        verify(filter).executeTask(any(), eq("module-info-ttl-index"));
        verifyNoMoreInteractions(filter);
    }
}
