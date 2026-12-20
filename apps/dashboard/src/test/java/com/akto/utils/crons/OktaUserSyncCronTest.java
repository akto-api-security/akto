package com.akto.utils.crons;

import com.akto.dao.ConfigsDao;
import com.akto.dao.billing.OrganizationsDao;
import com.akto.dto.Account;
import com.akto.dto.Config.OktaConfig;
import com.akto.util.AccountTask;
import com.akto.util.http_request.OktaApiClient;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.model.Filters;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.*;

public class OktaUserSyncCronTest {
    private final ConfigsDao configs = mock(ConfigsDao.class);
    private final AccountTask tasks = mock(AccountTask.class);
    private final OrganizationsDao organizations = mock(OrganizationsDao.class);
    private final PlanAccountFilter filter = new PlanAccountFilter(organizations, tasks, "false");
    private final OktaUserSyncCron cron = new OktaUserSyncCron();

    @Test
    public void noEnabledConfigsSkipsAccountsAndTokenReads() {
        when(configs.findDistinctFields(eq("_id"), eq(String.class), any())).thenReturn(Collections.emptySet());
        cron.syncEnabledAccounts(configs, filter);
        ArgumentCaptor<Bson> query = ArgumentCaptor.forClass(Bson.class);
        verify(configs).findDistinctFields(eq("_id"), eq(String.class), query.capture());
        Bson expected = Filters.and(Filters.regex("_id", "^" + OktaConfig.CONFIG_ID + "_"),
                Filters.eq("syncGroupsToUserTags", true));
        assertEquals(expected.toBsonDocument(Document.class, MongoClientSettings.getDefaultCodecRegistry()),
                query.getValue().toBsonDocument(Document.class, MongoClientSettings.getDefaultCodecRegistry()));
        verifyNoMoreInteractions(configs, tasks);
    }

    @Test
    public void enabledOktaAccountsMustAlsoHaveAnEligiblePlan() {
        PlanAccountFilter enabled = new PlanAccountFilter(organizations, tasks, "true");
        when(organizations.findDistinctFields(eq("accounts"), eq(Integer.class), any()))
                .thenReturn(new HashSet<>(Arrays.asList(42, 99)));
        enabled.initialize(mock(ScheduledExecutorService.class), () -> {});
        when(configs.findDistinctFields(eq("_id"), eq(String.class), any()))
                .thenReturn(new HashSet<>(Arrays.asList(OktaConfig.getOktaId(42), OktaConfig.getOktaId(7))));
        cron.syncEnabledAccounts(configs, enabled);
        verify(tasks).executeTaskForAccountIds(eq(Collections.singleton(42)), any(), eq("okta-user-sync"));
        verifyNoMoreInteractions(tasks);
    }

    @Test
    public void onlyCanonicalKeysReachAccountSelection() {
        when(configs.findDistinctFields(eq("_id"), eq(String.class), any())).thenReturn(new HashSet<>(Arrays.asList(
                OktaConfig.getOktaId(42), OktaConfig.getOktaId(7), OktaConfig.CONFIG_ID + "_bad",
                OktaConfig.CONFIG_ID + "_0008", OktaConfig.CONFIG_ID + "_9999999999999")));
        cron.syncEnabledAccounts(configs, filter);
        verify(tasks).executeTaskForAccountIds(eq(new HashSet<>(Arrays.asList(42, 7))), any(), eq("okta-user-sync"));
        verifyNoMoreInteractions(tasks);
    }

    @Test
    public void disabledAfterSelectionDoesNotContactOkta() {
        when(configs.findDistinctFields(eq("_id"), eq(String.class), any()))
                .thenReturn(Collections.singleton(OktaConfig.getOktaId(42)));
        OktaConfig disabled = new OktaConfig(42);
        disabled.setManagementApiToken("unused");
        when(configs.findOne(any(Bson.class))).thenReturn(disabled);
        doAnswer(call -> {
            Consumer<Account> sync = call.getArgument(1);
            sync.accept(new Account(42, "test"));
            return null;
        }).when(tasks).executeTaskForAccountIds(eq(Collections.singleton(42)), any(), eq("okta-user-sync"));
        try (MockedStatic<OktaApiClient> okta = mockStatic(OktaApiClient.class)) {
            cron.syncEnabledAccounts(configs, filter);
            verify(configs).findOne(any(Bson.class));
            okta.verifyNoInteractions();
        }
    }

    @Test
    public void lookupFailurePropagatesToSchedulerWithoutFallback() {
        when(configs.findDistinctFields(eq("_id"), eq(String.class), any())).thenThrow(new IllegalStateException());
        assertThrows(IllegalStateException.class, () -> cron.syncEnabledAccounts(configs, filter));
        verifyNoInteractions(tasks);
    }
}
