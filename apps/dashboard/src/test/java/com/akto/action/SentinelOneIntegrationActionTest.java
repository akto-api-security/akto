package com.akto.action;

import com.akto.MongoBasedTest;
import com.akto.dao.SentinelOneIntegrationDao;
import com.akto.dao.context.Context;
import com.akto.dao.jobs.AccountJobDao;
import com.akto.dto.jobs.AccountJob;
import com.akto.dto.jobs.JobStatus;
import com.akto.dto.sentinelone_integration.SentinelOneIntegration;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.model.Filters;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

public class SentinelOneIntegrationActionTest extends MongoBasedTest {
    private static final String URL = "http://127.0.0.1:18080";
    private static final Bson JOB = Filters.and(Filters.eq(AccountJob.JOB_TYPE, "SENTINELONE_AH"),
            Filters.eq(AccountJob.SUB_TYPE, "AGENT_APPLICATIONS"));

    @Before
    public void reset() {
        Context.accountId.set(ACCOUNT_ID);
        Context.contextSource.set(CONTEXT_SOURCE.API);
        SentinelOneIntegrationDao.instance.getMCollection().deleteMany(new Document());
        AccountJobDao.instance.getMCollection().deleteMany(JOB);
    }

    private SentinelOneIntegrationAction action(String mode) {
        SentinelOneIntegrationAction action = new SentinelOneIntegrationAction();
        action.setConsoleUrl(URL);
        action.setDataIngestionUrl(URL);
        action.setApiToken("t0k");
        if (mode != null) action.setDiscoveryMode(mode);
        return action;
    }

    private Document integration() {
        return SentinelOneIntegrationDao.instance.getMCollection().withDocumentClass(Document.class).find().first();
    }

    private AccountJob job(JobStatus status, String mode) {
        assertEquals(1, AccountJobDao.instance.getMCollection().countDocuments(JOB));
        AccountJob job = AccountJobDao.instance.findOne(JOB);
        assertEquals(status, job.getJobStatus());
        assertEquals(mode != null, job.getConfig().containsKey("discoveryMode"));
        assertEquals(mode, job.getConfig().get("discoveryMode"));
        return job;
    }

    private void save(String supplied, String expected) {
        assertEquals("SUCCESS", action(supplied).addSentinelOneIntegration());
        assertEquals(1, SentinelOneIntegrationDao.instance.getMCollection().countDocuments());
        Document stored = integration();
        assertEquals(expected != null, stored.containsKey("discoveryMode"));
        assertEquals(expected, stored.get("discoveryMode"));
        SentinelOneIntegration mapped = new ObjectMapper().convertValue(
                job(JobStatus.SCHEDULED, expected).getConfig(), SentinelOneIntegration.class);
        assertEquals(expected, mapped.getDiscoveryMode());
        assertEquals(URL, mapped.getConsoleUrl());
        assertEquals(URL, mapped.getDataIngestionUrl());
        assertEquals("t0k", mapped.getApiToken());
    }

    @Test
    public void dashboardSaveOmitsDiscoveryMode() {
        save(null, null);
    }

    @Test
    public void omittedModePreservesScannerUntilExplicitSwitch() {
        save("scanner", "scanner");
        save(null, "scanner");
        save("scripts", "scripts");
    }

    @Test
    public void invalidModeLeavesBothDocumentsUnchanged() {
        save("scanner", "scanner");
        Document before = integration();
        com.mongodb.client.MongoCollection<Document> jobs =
                AccountJobDao.instance.getMCollection().withDocumentClass(Document.class);
        Document original = jobs.find(JOB).first();
        SentinelOneIntegrationAction invalid = action("unknown");
        invalid.setApiToken("changed");
        assertEquals("ERROR", invalid.addSentinelOneIntegration());
        assertEquals(1, SentinelOneIntegrationDao.instance.getMCollection().countDocuments());
        assertEquals(before, integration());
        assertEquals(original, jobs.find(JOB).first());
        job(JobStatus.SCHEDULED, "scanner");
    }

    @Test
    public void removalClearsModeBeforeRescheduling() {
        save("scanner", "scanner");
        assertEquals("SUCCESS", new SentinelOneIntegrationAction().removeSentinelOneIntegration());
        assertNull(integration());
        job(JobStatus.STOPPED, null);
        save(null, null);
    }
}
