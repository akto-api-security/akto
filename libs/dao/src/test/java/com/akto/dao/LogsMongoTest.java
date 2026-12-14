package com.akto.dao;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.akto.dao.context.Context;
import java.util.Arrays;
import org.junit.Test;

public class LogsMongoTest {

    @Test
    public void emptyListMeansNoAccount() {
        assertFalse(LogsMongo.parseAll(""));
        assertTrue(LogsMongo.parseIds("").isEmpty());
    }

    @Test
    public void listMeansOnlyThoseAccounts() {
        assertFalse(LogsMongo.parseAll("1000000,1758595089"));
        assertTrue(LogsMongo.parseIds("1000000, 1758595089,nginx").size() == 2);
        assertTrue(LogsMongo.parseIds("1000000, 1758595089,nginx").containsAll(Arrays.asList(1000000, 1758595089)));
    }

    @Test
    public void starMeansEveryAccount() {
        assertTrue(LogsMongo.parseAll("*"));
        assertTrue(LogsMongo.parseAll("1000000, *"));
    }

    /** No per-account list any more: every account qualifies, a missing account context never does. */
    @Test
    public void everyAccountQualifiesExceptNoContext() {
        assertTrue(LogsMongo.isAccountEnabled(1000000));
        assertTrue(LogsMongo.isAccountEnabled(1758595089));
        assertFalse(LogsMongo.isAccountEnabled(null));
    }

    /** Default env (LOG_MONGO_CONN not set): nothing is routed, for any account, so every DAO stays on the main Mongo. */
    @Test
    public void nothingRoutedWithoutConnection() {
        assertFalse(LogsMongo.isEnabled());
        Context.accountId.set(1000000);
        try {
            assertFalse(LogsMongo.isRouted(DashboardLogsDao.instance));
            assertFalse(LogsMongo.isRouted(CyborgLogsDao.instance));
            assertFalse(LogsMongo.isRouted(LogsDao.instance));
        } finally {
            Context.accountId.remove();
        }
    }
}
