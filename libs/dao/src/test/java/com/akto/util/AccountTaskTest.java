package com.akto.util;

import com.akto.dto.Account;
import com.mongodb.MongoClientSettings;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import java.util.Collections;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.*;

public class AccountTaskTest {
    private final AccountTask tasks = mock(AccountTask.class);
    private final Consumer<Account> consumer = account -> {};

    @Test
    public void restrictedTaskQueriesOnlyRequestedActiveAccounts() {
        doCallRealMethod().when(tasks).executeTaskForAccountIds(anySet(), any(), anyString());
        tasks.executeTaskForAccountIds(Collections.singleton(1758787662), consumer, "rolling-reboot");
        ArgumentCaptor<Bson> query = ArgumentCaptor.forClass(Bson.class);
        verify(tasks).runForAccounts(query.capture(), eq(consumer), eq("rolling-reboot"));
        assertEquals(Document.parse("{$and:[{$or:[{inactive:{$exists:false}},{inactive:false}]},{_id:{$in:[1758787662]}}]}")
                .toBsonDocument(Document.class, MongoClientSettings.getDefaultCodecRegistry()),
                query.getValue().toBsonDocument(Document.class, MongoClientSettings.getDefaultCodecRegistry()));
    }

    @Test
    public void emptySelectionDoesNotQueryAccounts() {
        doCallRealMethod().when(tasks).executeTaskForAccountIds(anySet(), any(), anyString());
        tasks.executeTaskForAccountIds(Collections.emptySet(), consumer, "empty");
        verify(tasks, never()).runForAccounts(any(), any(), anyString());
    }
}
