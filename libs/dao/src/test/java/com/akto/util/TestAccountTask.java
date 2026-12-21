package com.akto.util;

import com.akto.dao.AccountsDao;
import com.akto.dao.context.Context;
import com.akto.utils.MongoBasedTest;
import org.bson.Document;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class TestAccountTask extends MongoBasedTest {
    @Test
    public void restrictsIdsWithoutChangingEligibilityOrOtherCallers() {
        int excluded = AccountTask.inactiveAccountsSet.iterator().next();
        AccountsDao.instance.getMCollection().withDocumentClass(Document.class).insertMany(Arrays.asList(
                new Document("_id", 1).append("inactive", false),
                new Document("_id", 2),
                new Document("_id", 3).append("inactive", true),
                new Document("_id", 4),
                new Document("_id", excluded)));

        Set<Integer> visited = new HashSet<>();
        try {
            AccountTask.instance.executeTaskForAccountIds(Arrays.asList(1, 2, 3, excluded),
                    account -> {
                        assertEquals(Integer.valueOf(account.getId()), Context.accountId.get());
                        visited.add(account.getId());
                    }, "selected");
            assertEquals(new HashSet<>(Arrays.asList(1, 2)), visited);

            visited.clear();
            AccountTask.instance.executeTaskForAccountIds(Collections.emptyList(),
                    account -> visited.add(account.getId()), "empty");
            assertTrue(visited.isEmpty());

            AccountTask.instance.executeTask(account -> visited.add(account.getId()), "all");
            assertEquals(new HashSet<>(Arrays.asList(1, 2, 4)), visited);
        } finally {
            Context.accountId.set(ACCOUNT_ID);
        }
    }
}
