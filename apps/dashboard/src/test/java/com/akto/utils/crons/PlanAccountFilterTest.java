package com.akto.utils.crons;

import com.akto.dao.billing.OrganizationsDao;
import com.akto.dto.Account;
import com.akto.util.AccountTask;
import com.mongodb.MongoClientSettings;
import org.bson.BsonDocument;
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
        assertEquals(true, disabled.isReady());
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
    public void organizationQueriesPreservePlanAndMembershipConstraints() {
        PlanAccountFilter disabled = new PlanAccountFilter(organizations, tasks, null);
        assertEquals(new BsonDocument(), disabled.organizationFilter()
                .toBsonDocument(Document.class, MongoClientSettings.getDefaultCodecRegistry()));
        assertEquals(BsonDocument.parse("{accounts: {$in: [42]}}"), disabled.organizationForAccount(42)
                .toBsonDocument(Document.class, MongoClientSettings.getDefaultCodecRegistry()));
        assertEquals(BsonDocument.parse("{$and: [{planType: {$in: ['Enterprise','Professional','Trial','TRIAL']}},"
                + "{accounts: {$in: [42]}}]}"), filter.organizationForAccount(42)
                .toBsonDocument(Document.class, MongoClientSettings.getDefaultCodecRegistry()));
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
        assertEquals(false, filter.isReady());
        scheduled(1, TimeUnit.MINUTES).run();
        assertEquals(true, filter.isReady());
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
