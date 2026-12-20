package com.akto.utils.crons;

import com.akto.billing.UsageMetricUtils;
import com.akto.dao.billing.OrganizationsDao;
import com.akto.dto.Account;
import com.akto.dto.billing.Organization;
import com.akto.task.Cluster;
import com.akto.util.AccountTask;
import com.akto.util.UsageUtils;
import com.mongodb.BasicDBObject;
import com.mongodb.MongoClientSettings;
import org.bson.BsonDocument;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.function.Consumer;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class TokenGeneratorCronTest {
    private final OrganizationsDao organizations = mock(OrganizationsDao.class);
    private final AccountTask tasks = mock(AccountTask.class);
    private final PlanAccountFilter filter = new PlanAccountFilter(organizations, tasks, "false");
    private final TokenGeneratorCron cron = new TokenGeneratorCron();

    private Organization org(String id, Integer... accounts) {
        return new Organization(id, id, null, new HashSet<>(Arrays.asList(accounts)), false);
    }

    private void visitAccount(int id) {
        doAnswer(call -> {
            Consumer<Account> action = call.getArgument(1);
            action.accept(new Account(id, "test"));
            return null;
        }).when(tasks).executeTaskForAccountIds(anySet(), any(), eq("token-generator-cron"));
    }

    @Test
    public void selectsOrganizationMembersOnceAcrossPlans() {
        when(organizations.findAll(any(Bson.class), any(Bson.class)))
                .thenReturn(Arrays.asList(org("a", 1, 2), org("b", 3), new Organization()));
        cron.runSweep(organizations, tasks, filter);
        verify(organizations).findAll(any(Bson.class), any(Bson.class));
        verify(tasks).executeTaskForAccountIds(eq(new HashSet<>(Arrays.asList(1, 2, 3))), any(), eq("token-generator-cron"));
        verifyNoMoreInteractions(organizations, tasks);
    }

    @Test
    public void planFilterRestrictsMembershipAndDuplicateLookup() {
        PlanAccountFilter enabled = new PlanAccountFilter(organizations, tasks, "true");
        when(organizations.findAll(any(Bson.class), any(Bson.class))).thenReturn(Arrays.asList(org("a", 1), org("b", 1)));
        visitAccount(1);
        try (MockedStatic<Cluster> lock = mockStatic(Cluster.class)) {
            lock.when(() -> Cluster.callDibs(Cluster.TOKEN_GENERATOR_CRON, 600, 60)).thenReturn(true);
            cron.runSweep(organizations, tasks, enabled);
            verify(organizations).findAll(eq(enabled.organizationFilter()), any(Bson.class));
            verify(organizations).findOne(eq(enabled.organizationForAccount(1)));
        }
    }

    @Test
    public void emptyOrFailedLookupNeverStartsFullSweep() {
        when(organizations.findAll(any(Bson.class), any(Bson.class))).thenReturn(Collections.emptyList())
                .thenThrow(new IllegalStateException());
        cron.runSweep(organizations, tasks, filter);
        assertThrows(IllegalStateException.class, () -> cron.runSweep(organizations, tasks, filter));
        verifyNoInteractions(tasks);
    }

    @Test
    public void lockRequiredBeforeBilling() {
        when(organizations.findAll(any(Bson.class), any(Bson.class))).thenReturn(Collections.singletonList(org("a", 1)));
        visitAccount(1);
        try (MockedStatic<Cluster> lock = mockStatic(Cluster.class);
             MockedStatic<UsageMetricUtils> billing = mockStatic(UsageMetricUtils.class)) {
            cron.runSweep(organizations, tasks, filter);
            lock.verify(() -> Cluster.callDibs(Cluster.TOKEN_GENERATOR_CRON, 600, 60));
            billing.verifyNoInteractions();
        }
    }

    @Test
    public void ambiguousMembershipUsesExistingLookupAndFailedResponseSkipsWrite() {
        when(organizations.findAll(any(Bson.class), any(Bson.class))).thenReturn(Arrays.asList(org("a", 1), org("b", 1)));
        when(organizations.findOne(any(Bson.class))).thenReturn(org("b", 1));
        visitAccount(1);
        try (MockedStatic<Cluster> lock = mockStatic(Cluster.class);
             MockedStatic<UsageMetricUtils> billing = mockStatic(UsageMetricUtils.class);
             MockedStatic<UsageUtils> storage = mockStatic(UsageUtils.class)) {
            lock.when(() -> Cluster.callDibs(Cluster.TOKEN_GENERATOR_CRON, 600, 60)).thenReturn(true);
            cron.runSweep(organizations, tasks, filter);
            verify(organizations).findOne(eq(filter.organizationForAccount(1)));
            billing.verify(() -> UsageMetricUtils.fetchFromBillingService("saveToken",
                    new BasicDBObject("orgId", "b").append("accountId", 1)));
            storage.verifyNoInteractions();
        }
    }

    @Test
    public void validResponseUsesInsertOnlyCreationFields() {
        try (MockedStatic<UsageMetricUtils> billing = mockStatic(UsageMetricUtils.class);
             MockedStatic<UsageUtils> storage = mockStatic(UsageUtils.class)) {
            BasicDBObject fields = new BasicDBObject("updatedAt", 123).append("token", "test-value");
            billing.when(() -> UsageMetricUtils.fetchFromBillingService(eq("saveToken"), any()))
                    .thenReturn(new BasicDBObject("tokens", fields));
            TokenGeneratorCron.refreshToken("a", 1);
            ArgumentCaptor<Bson> updates = ArgumentCaptor.forClass(Bson.class);
            storage.verify(() -> UsageUtils.saveToken(eq("a"), eq(1), updates.capture(), any(), eq("test-value")));
            BsonDocument bson = updates.getValue().toBsonDocument(Document.class, MongoClientSettings.getDefaultCodecRegistry());
            assertTrue(bson.getDocument("$setOnInsert").containsKey("createdAt"));
            assertEquals(1, bson.getDocument("$setOnInsert").getInt32("accountId").getValue());
            assertEquals("a", bson.getDocument("$setOnInsert").getString("orgId").getValue());
            assertEquals(BsonDocument.parse("{updatedAt:123}"), bson.getDocument("$set"));
        }
    }
}
