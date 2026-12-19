package com.akto.utils.crons;

import com.akto.dao.billing.OrganizationsDao;
import com.akto.dto.Account;
import com.akto.util.AccountTask;
import com.mongodb.MongoClientSettings;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

public class PlanAccountFilterTest {
    private final OrganizationsDao organizations = mock(OrganizationsDao.class);
    private final ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
    private final Runnable startJobs = mock(Runnable.class);
    private final AccountTask tasks = mock(AccountTask.class);
    private final PlanAccountFilter filter = new PlanAccountFilter(organizations, tasks, "true");
    private final Consumer<Account> consumer = account -> fail("Unexpected account processing");

    @Test
    public void allAccountsBypassesBilling() {
        PlanAccountFilter disabled = new PlanAccountFilter(organizations, tasks, "false");
        disabled.initialize(executor, startJobs);
        verify(startJobs).run();
        verifyNoInteractions(executor);
        disabled.executeTask(consumer, "test");
        verify(tasks).executeTask(consumer, "test");
        verifyNoInteractions(organizations);
    }

    @Test
    public void unsetFlagPreservesExistingAccountSelection() {
        new PlanAccountFilter(organizations, tasks, null).executeTask(consumer, "test");
        verify(tasks).executeTask(consumer, "test");
        verifyNoInteractions(organizations);
    }

    @Test
    public void restrictsSelectionToNamedPlans() {
        Set<Integer> ids = Collections.singleton(42);
        when(organizations.findDistinctFields(eq("accounts"), eq(Integer.class), any())).thenReturn(ids);
        filter.initialize(executor, () -> filter.executeTask(consumer, "test"));
        filter.executeTask(consumer, "another-job");
        ArgumentCaptor<Bson> query = ArgumentCaptor.forClass(Bson.class);
        verify(organizations).findDistinctFields(eq("accounts"), eq(Integer.class), query.capture());
        assertEquals(Document.parse("{planType: {$in: ['Enterprise','Professional','Trial','TRIAL']}}")
            .toBsonDocument(Document.class, MongoClientSettings.getDefaultCodecRegistry()),
            query.getValue().toBsonDocument(Document.class, MongoClientSettings.getDefaultCodecRegistry()));
        verify(tasks).executeTaskForAccountIds(ids, consumer, "test");
        verify(tasks).executeTaskForAccountIds(ids, consumer, "another-job");
        verifyNoMoreInteractions(tasks, organizations);
    }

    @Test
    public void toolClassificationAndPostureShareOnePlanLookup() {
        Set<Integer> ids = Collections.singleton(42);
        when(organizations.findDistinctFields(eq("accounts"), eq(Integer.class), any())).thenReturn(ids);
        filter.initialize(executor, () -> {
            new ToolClassificationCron().runScheduledAccounts(filter);
            new AgenticPostureScoreCron().runScheduledAccounts(filter);
        });
        verify(organizations).findDistinctFields(eq("accounts"), eq(Integer.class), any());
        verify(tasks).executeTaskForAccountIds(eq(ids), any(), eq("tool-classification-cron"));
        verify(tasks).executeTaskForAccountIds(eq(ids), any(), eq("agentic-posture-score-cron"));
        verifyNoMoreInteractions(tasks, organizations);
    }

    @Test
    public void posturePreservesOriginalSelectionWhenFlagIsUnset() {
        new AgenticPostureScoreCron().runScheduledAccounts(new PlanAccountFilter(organizations, tasks, null));
        verify(tasks).executeTask(any(), eq("agentic-posture-score-cron"));
        verifyNoMoreInteractions(tasks, organizations);
    }

    @Test
    public void postureSkipsFailedRefreshAndUsesNewIdsAfterRecovery() {
        when(organizations.findDistinctFields(eq("accounts"), eq(Integer.class), any()))
            .thenReturn(Collections.singleton(7)).thenThrow(new IllegalStateException("unavailable"))
            .thenReturn(Collections.singleton(9));
        AgenticPostureScoreCron cron = new AgenticPostureScoreCron();
        filter.initialize(executor, startJobs);
        scheduled(6, TimeUnit.HOURS).run();
        cron.runScheduledAccounts(filter);
        verifyNoInteractions(tasks);
        scheduled(1, TimeUnit.MINUTES).run();
        cron.runScheduledAccounts(filter);
        verify(tasks).executeTaskForAccountIds(eq(Collections.singleton(9)), any(), eq("agentic-posture-score-cron"));
        verifyNoMoreInteractions(tasks);
    }

    @Test
    public void periodicTaskCanRunAgainAfterAccountQueryFails() {
        Set<Integer> ids = Collections.singleton(42);
        when(organizations.findDistinctFields(eq("accounts"), eq(Integer.class), any())).thenReturn(ids);
        filter.initialize(executor, startJobs);
        doThrow(new IllegalStateException()).doNothing().when(tasks).executeTaskForAccountIds(ids, consumer, "test");
        filter.executeTaskSafely(consumer, "test");
        filter.executeTaskSafely(consumer, "test");
        verify(tasks, times(2)).executeTaskForAccountIds(ids, consumer, "test");
        verifyNoMoreInteractions(tasks);
    }

    @Test
    public void emptySelectionSkipsAccountLookup() {
        when(organizations.findDistinctFields(eq("accounts"), eq(Integer.class), any()))
            .thenReturn(Collections.emptySet());
        filter.initialize(executor, startJobs);
        filter.executeTask(consumer, "test");
        verifyNoInteractions(tasks);
    }

    private Runnable scheduled(long delay, TimeUnit unit) {
        ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
        verify(executor).schedule(callback.capture(), eq(delay), eq(unit));
        return callback.getValue();
    }

    @Test
    public void initialFailureDelaysJobsUntilMongoReadSucceeds() {
        when(organizations.findDistinctFields(eq("accounts"), eq(Integer.class), any()))
            .thenThrow(new IllegalStateException("unavailable")).thenReturn(Collections.singleton(7));
        filter.initialize(executor, startJobs);
        filter.executeTask(consumer, "test");
        verifyNoInteractions(startJobs, tasks);
        scheduled(1, TimeUnit.MINUTES).run();
        verify(startJobs).run();
        filter.executeTask(consumer, "test");
        verify(tasks).executeTaskForAccountIds(Collections.singleton(7), consumer, "test");
    }

    @Test
    public void refreshReplacesMembershipAndNeverRestartsJobs() {
        when(organizations.findDistinctFields(eq("accounts"), eq(Integer.class), any()))
            .thenReturn(Collections.singleton(7)).thenReturn(Collections.singleton(8));
        filter.initialize(executor, startJobs);
        scheduled(6, TimeUnit.HOURS).run();
        filter.executeTask(consumer, "test");
        verify(tasks).executeTaskForAccountIds(Collections.singleton(8), consumer, "test");
        verify(startJobs).run();
    }

    @Test
    public void failedRefreshPausesProcessingUntilRecovery() {
        when(organizations.findDistinctFields(eq("accounts"), eq(Integer.class), any()))
            .thenReturn(Collections.singleton(7)).thenThrow(new IllegalStateException("unavailable"))
            .thenReturn(Collections.singleton(9));
        filter.initialize(executor, startJobs);
        scheduled(6, TimeUnit.HOURS).run();
        filter.executeTask(consumer, "test");
        verifyNoInteractions(tasks);
        scheduled(1, TimeUnit.MINUTES).run();
        filter.executeTask(consumer, "test");
        verify(tasks).executeTaskForAccountIds(Collections.singleton(9), consumer, "test");
        verify(startJobs).run();
    }
}
