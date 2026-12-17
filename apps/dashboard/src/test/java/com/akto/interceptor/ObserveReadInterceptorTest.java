package com.akto.interceptor;

import com.akto.dao.ApiCollectionStatsMetaDao;
import com.akto.dao.ApiCollectionsDao;
import com.akto.dao.ApiInfoDao;
import com.akto.dao.MCollection;
import com.akto.dao.McpAuditInfoDao;
import com.akto.dao.SingleTypeInfoDao;
import com.akto.dao.context.Context;
import com.mongodb.ReadPreference;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.opensymphony.xwork2.ActionInvocation;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class ObserveReadInterceptorTest {
    @Test
    public void onlyDataReadsChangeAndFailureRestoresRequestThread() throws Exception {
        MongoClient previous = MCollection.clients[0];
        Integer account = Context.accountId.get();
        try (MongoClient client = MongoClients.create("mongodb://127.0.0.1:27017/?readPreference=primary")) {
            MCollection.clients[0] = client;
            Context.accountId.set(1000000);
            ActionInvocation action = mock(ActionInvocation.class);
            when(action.invoke()).thenAnswer(call -> {
                assertEquals(ReadPreference.secondaryPreferred(), ApiInfoDao.instance.getMCollection().getReadPreference());
                assertEquals(ReadPreference.secondaryPreferred(), SingleTypeInfoDao.instance.getMCollection().getReadPreference());
                assertEquals(ReadPreference.secondaryPreferred(), McpAuditInfoDao.instance.getMCollection().getReadPreference());
                assertEquals(ReadPreference.primary(), ApiCollectionsDao.instance.getMCollection().getReadPreference());
                assertEquals(ReadPreference.primary(), ApiCollectionStatsMetaDao.instance.getMCollection().getReadPreference());
                throw new IllegalStateException("action failed");
            });
            try {
                new ObserveReadInterceptor().intercept(action);
                fail("Expected action failure");
            } catch (IllegalStateException expected) {
                assertEquals("action failed", expected.getMessage());
            }
            assertEquals(ReadPreference.primary(), ApiInfoDao.instance.getMCollection().getReadPreference());
        } finally {
            MCollection.clients[0] = previous;
            if (account == null) Context.accountId.remove();
            else Context.accountId.set(account);
        }
    }
}
