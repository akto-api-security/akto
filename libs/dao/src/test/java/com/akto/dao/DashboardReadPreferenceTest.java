package com.akto.dao;

import com.akto.dao.billing.UningestedApiOverageDao;
import com.akto.dao.context.Context;
import com.akto.dao.testing.TestingRunResultSummariesDao;
import com.akto.dao.testing_run_findings.TestingRunIssuesDao;
import com.akto.dao.monitoring.ModuleInfoDao;
import com.akto.dao.test_editor.YamlTemplateDao;
import com.akto.dao.agentic_sessions.UserAnalysisDataDao;
import com.akto.dao.testing.sources.TestSourceConfigsDao;
import com.mongodb.ReadPreference;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class DashboardReadPreferenceTest {
    @Test
    public void onlyDashboardQueriesPreferSecondaries() {
        MongoClient previous = MCollection.clients[0];
        Integer previousAccount = Context.accountId.get();
        // Reading collection settings requires no running MongoDB or database operations.
        try (MongoClient client = MongoClients.create("mongodb://127.0.0.1:27017/?readPreference=primary")) {
            MCollection.clients[0] = client;
            Context.accountId.set(1000000);
            assertRouting(ApiCollectionsDao.instance, ApiCollectionsDao.dashboardReads);
            assertRouting(ApiCollectionStatsDao.instance, ApiCollectionStatsDao.dashboardReads);
            assertRouting(CodeAnalysisApiInfoDao.instance, CodeAnalysisApiInfoDao.dashboardReads);
            assertRouting(CodeAnalysisCollectionDao.instance, CodeAnalysisCollectionDao.dashboardReads);
            assertRouting(McpAuditInfoDao.instance, McpAuditInfoDao.dashboardReads);
            assertRouting(AgentUsersDao.instance, AgentUsersDao.dashboardReads);
            assertRouting(ModuleInfoDao.instance, ModuleInfoDao.dashboardReads);
            assertRouting(YamlTemplateDao.instance, YamlTemplateDao.dashboardReads);
            assertRouting(UserAnalysisDataDao.instance, UserAnalysisDataDao.dashboardReads);
            assertRouting(TestSourceConfigsDao.instance, TestSourceConfigsDao.dashboardReads);
            assertRouting(SensitiveParamInfoDao.instance, SensitiveParamInfoDao.dashboardReads);
            assertRouting(ApiInfoDao.instance, ApiInfoDao.dashboardReads);
            assertRouting(SingleTypeInfoDao.instance, SingleTypeInfoDao.dashboardReads);
            assertRouting(TestingRunIssuesDao.instance, TestingRunIssuesDao.dashboardReads);
            assertRouting(TestingRunResultSummariesDao.instance, TestingRunResultSummariesDao.dashboardReads);
            assertRouting(UningestedApiOverageDao.instance, UningestedApiOverageDao.dashboardReads);
        } finally {
            MCollection.clients[0] = previous;
            if (previousAccount == null) Context.accountId.remove();
            else Context.accountId.set(previousAccount);
        }
    }

    private <T> void assertRouting(MCollection<T> normal, MCollection<T> dashboard) {
        assertEquals(normal.getMCollection().getNamespace(), dashboard.getMCollection().getNamespace());
        assertEquals(ReadPreference.secondaryPreferred(), dashboard.getMCollection().getReadPreference());
        assertEquals(ReadPreference.primary(), normal.getMCollection().getReadPreference());
    }
}
