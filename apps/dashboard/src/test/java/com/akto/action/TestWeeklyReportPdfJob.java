package com.akto.action;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;

import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.bson.Document;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;

import com.akto.billing.UsageMetricUtils;
import com.akto.dao.CustomRoleDao;
import com.akto.dao.RBACDao;
import com.akto.dao.RbacCacheVersionDao;
import com.akto.dao.UsersDao;
import com.akto.dao.context.Context;
import com.akto.dao.reports.WeeklyReportDao;
import com.akto.dao.reports.WeeklyReportPdfJobDao;
import com.akto.dto.CustomRole;
import com.akto.dto.RBAC;
import com.akto.dto.User;
import com.akto.dto.UserAccountEntry;
import com.akto.dto.billing.FeatureAccess;
import com.akto.dto.rbac.RbacEnums.Feature;
import com.akto.dto.rbac.RbacEnums.ReadWriteAccess;
import com.akto.dto.rbac.UsersCollectionsList;
import com.akto.dto.reports.WeeklyReport;
import com.akto.dto.reports.WeeklyReportPdfJob;
import com.akto.usage.UsageMetricCalculator;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.utils.ArgusScopeTestBase;
import com.akto.utils.weekly_report.WeeklyReportCategory;
import com.akto.utils.weekly_report.WeeklyReportPolicy;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;

/* Who can open the weekly report, and who can fetch a PDF that was started. Real roles and records; only the printer is mocked. */
public class TestWeeklyReportPdfJob extends ArgusScopeTestBase {

    private static final int OTHER_ACCOUNT = ACCOUNT_ID + 1;
    private static final String UNKNOWN = "Unknown download";

    private MockedStatic<UsageMetricUtils> grants;
    private MockedStatic<PDFDownloadService> printer;

    @Before
    public void setupReport() {
        WeeklyReportDao.instance.deleteAll(new BasicDBObject());
        WeeklyReportPdfJobDao.instance.deleteAll(new BasicDBObject());
        Map<String, UserAccountEntry> accounts = new HashMap<>();
        accounts.put(String.valueOf(ACCOUNT_ID), new UserAccountEntry(ACCOUNT_ID));
        accounts.put(String.valueOf(OTHER_ACCOUNT), new UserAccountEntry(OTHER_ACCOUNT));
        UsersDao.instance.getMCollection().updateMany(new BasicDBObject(), Updates.set(User.ACCOUNTS, accounts));
        grants = mockStatic(UsageMetricUtils.class);
        grants.when(() -> UsageMetricUtils.getFeatureAccessSaas(anyInt(), anyString())).thenReturn(FeatureAccess.fullAccess);
        printer = mockStatic(PDFDownloadService.class);
        printerAnswers("COMPLETED", "pdf");
    }

    @After
    public void closeMocks() {
        printer.close();
        grants.close();
        Context.accountId.set(ACCOUNT_ID);
    }

    private static WeeklyReportAction action(int userId, String jobId) {
        User user = UsersDao.instance.findOne(Filters.eq("_id", userId));
        WeeklyReportAction action = new WeeklyReportAction();
        action.setSession(new HashMap<>(Collections.singletonMap("user", user)));
        action.setJobId(jobId);
        Context.userId.set(userId);
        return action;
    }

    private static String start(int userId) {
        WeeklyReportAction action = action(userId, null);
        assertEquals("SUCCESS", action.downloadWeeklyReportPdf());
        assertNotNull(action.getJobId());
        return action.getJobId();
    }

    private static void assertDownloads(int userId, String jobId) {
        WeeklyReportAction action = action(userId, jobId);
        assertEquals("SUCCESS", action.downloadWeeklyReportPdf());
        assertEquals("pdf", action.getPdf());
    }

    private static void assertRefused(WeeklyReportAction action, String error) {
        assertNotEquals("SUCCESS", action.downloadWeeklyReportPdf());
        assertNull(action.getPdf());
        assertTrue(action.getActionErrors().toString(), action.getActionErrors().toString().contains(error));
    }

    private static List<WeeklyReport> saved() {
        return WeeklyReportDao.instance.findAll(new BasicDBObject());
    }

    private void printerAnswers(String status, String pdf) {
        printer.when(() -> PDFDownloadService.pollWeeklyJob(anyString(), anyString(), anyLong())).thenReturn(
                JsonNodeFactory.instance.objectNode().put("status", status).put("base64PDF", pdf));
    }

    private void assertPrinterPolled(int times) {
        printer.verify(times(times), () -> PDFDownloadService.pollWeeklyJob(anyString(), anyString(), anyLong()));
    }

    private static void setRole(int userId, String role) {
        setRole(userId, CONTEXT_SOURCE.AGENTIC, role);
    }

    private static void setRole(int userId, CONTEXT_SOURCE product, String role) {
        RBACDao.instance.updateOneNoUpsert(Filters.eq(RBAC.USER_ID, userId),
                Updates.set(RBAC.SCOPE_ROLE_MAPPING + "." + product.name(), role));
        RbacCacheVersionDao.accessChanged(ACCOUNT_ID);
    }

    private static boolean canView(int userId) {
        WeeklyReportAction action = action(userId, null);
        action.weeklyReportAccess();
        return action.isAllowed();
    }

    @Test
    public void everyRoleInTheProductCanOpenTheReportExceptNoAccess() {
        for (RBAC.Role role : RBAC.Role.values()) {
            setRole(MEMBER, role.name());
            assertEquals(role.name(), role != RBAC.Role.NO_ACCESS, canView(MEMBER));
        }
        assertTrue(canView(TEAM_A_MEMBER));
        setRole(MEMBER, "DELETED_ROLE");
        assertFalse(canView(MEMBER));
    }

    private static String roleShown(int userId) {
        WeeklyReportAction action = action(userId, null);
        action.weeklyReportAccess();
        return action.getRoleName();
    }

    @Test
    public void theAccessCheckNamesTheRoleInTheProduct() {
        for (RBAC.Role role : RBAC.Role.values()) {
            setRole(MEMBER, role.name());
            assertEquals(role == RBAC.Role.NO_ACCESS ? null : role.name(), roleShown(MEMBER));
        }
        // Older records store the display name
        setRole(MEMBER, RBAC.Role.MEMBER.getName());
        assertEquals("MEMBER", roleShown(MEMBER));
        insertCustomRole("GUARDRAIL_GUEST", "GUEST");
        setRole(MEMBER, "GUARDRAIL_GUEST");
        assertEquals("GUARDRAIL_GUEST", roleShown(MEMBER));
        setRole(MEMBER, CONTEXT_SOURCE.ENDPOINT, "DEVELOPER");
        Context.contextSource.set(CONTEXT_SOURCE.ENDPOINT);
        assertEquals("DEVELOPER", roleShown(MEMBER));
    }

    @Test
    public void accessFollowsTheRoleInEachProduct() {
        assertTrue(canView(MEMBER));
        Context.contextSource.set(CONTEXT_SOURCE.ENDPOINT);
        assertFalse(canView(MEMBER));
        setRole(MEMBER, CONTEXT_SOURCE.ENDPOINT, "GUEST");
        assertTrue(canView(MEMBER));
    }

    @Test
    public void theOwnerDownloadsAndTheRecordExpires() {
        String jobId = start(MEMBER);
        assertDownloads(MEMBER, jobId);
        WeeklyReportPdfJob job = WeeklyReportPdfJobDao.instance.findOwn(jobId, MEMBER, WeeklyReportCategory.AGENTIC.name());
        long minutes = (job.getExpireAt().getTime() - System.currentTimeMillis()) / 60_000;
        assertTrue(minutes >= 8 && minutes <= 10);

        WeeklyReportPdfJobDao.instance.updateOneNoUpsert(Filters.eq(WeeklyReportPdfJob.ID, jobId),
                Updates.set(WeeklyReportPdfJob.EXPIRE_AT, new Date(System.currentTimeMillis() - 1000)));
        assertRefused(action(MEMBER, jobId), UNKNOWN);
        assertPrinterPolled(1);
    }

    @Test
    public void aDownloadedPdfIsSavedOnceForItsOwnerUnderTheWeekItWasStartedFor() {
        String jobId = start(MEMBER);
        assertEquals(WeeklyReportAction.lastWeek(Context.now()).toString(),
                WeeklyReportPdfJobDao.instance.findOwn(jobId, MEMBER, WeeklyReportCategory.AGENTIC.name()).getWeekStart());
        // As if Monday came between the start and the download
        WeeklyReportPdfJobDao.instance.updateOneNoUpsert(Filters.eq(WeeklyReportPdfJob.ID, jobId),
                Updates.set("weekStart", "2026-12-14"));
        assertDownloads(MEMBER, jobId);
        assertDownloads(MEMBER, jobId);

        assertEquals(1, saved().size());
        WeeklyReport report = saved().get(0);
        assertEquals(jobId, report.getId());
        assertEquals(MEMBER, report.getUserId());
        assertEquals("AGENTIC", report.getCategory());
        assertEquals("2026-12-14", report.getWeekStart());
        assertEquals(WeeklyReport.Source.DOWNLOAD, report.getSource());
        assertEquals("pdf", report.getPdfReportString());
        assertTrue(Math.abs(Context.now() - report.getCreatedAt()) < 60);
    }

    @Test
    public void unfinishedFailedOrUnknownDownloadsAreNotSaved() {
        String jobId = start(MEMBER);
        for (String status : new String[] { "IN_PROGRESS", "FAILED" }) {
            printerAnswers(status, null);
            assertEquals("SUCCESS", action(MEMBER, jobId).downloadWeeklyReportPdf());
        }
        printerAnswers("COMPLETED", "pdf");
        assertRefused(action(ADMIN, jobId), UNKNOWN);
        assertTrue(saved().isEmpty());
    }

    @Test
    public void aFinishedDownloadWithoutAPdfIsNotSaved() {
        String jobId = start(MEMBER);
        for (String empty : new String[] { null, "", " " }) {
            printerAnswers("COMPLETED", empty);
            assertEquals("SUCCESS", action(MEMBER, jobId).downloadWeeklyReportPdf());
            assertTrue(saved().isEmpty());
        }
    }

    @Test
    public void aPdfTooLargeForMongoStillDownloads() {
        String jobId = start(MEMBER);
        String large = String.join("", Collections.nCopies(17 * 1024 * 1024, "a"));
        printerAnswers("COMPLETED", large);
        WeeklyReportAction action = action(MEMBER, jobId);
        assertEquals("SUCCESS", action.downloadWeeklyReportPdf());
        assertEquals(large.length(), action.getPdf().length());
        assertTrue(saved().isEmpty());
    }

    @Test
    public void mongoDeletesExpiredRecords() {
        WeeklyReportPdfJobDao.instance.createIndicesIfAbsent();
        boolean ttl = false;
        for (Document index : WeeklyReportPdfJobDao.instance.getMCollection().listIndexes()) {
            ttl |= index.containsKey("expireAfterSeconds") && ((Document) index.get("key")).containsKey(WeeklyReportPdfJob.EXPIRE_AT);
        }
        assertTrue(ttl);
    }

    @Test
    public void anotherUserAccountOrProductNeverReachesThePrinter() {
        String jobId = start(MEMBER);
        assertRefused(action(ADMIN, jobId), UNKNOWN);

        setRoleInOtherProductAndAccount();
        Context.contextSource.set(CONTEXT_SOURCE.ENDPOINT);
        assertRefused(action(MEMBER, jobId), UNKNOWN);

        Context.contextSource.set(CONTEXT_SOURCE.AGENTIC);
        Context.accountId.set(OTHER_ACCOUNT);
        assertRefused(action(MEMBER, jobId), UNKNOWN);

        assertPrinterPolled(0);
        // None of those attempts cancels the owner's download
        Context.accountId.set(ACCOUNT_ID);
        assertDownloads(MEMBER, jobId);
    }

    private static void setRoleInOtherProductAndAccount() {
        Map<String, String> mapping = new HashMap<>();
        mapping.put(CONTEXT_SOURCE.AGENTIC.name(), "MEMBER");
        mapping.put(CONTEXT_SOURCE.ENDPOINT.name(), "MEMBER");
        RBACDao.instance.updateOneNoUpsert(Filters.eq(RBAC.USER_ID, MEMBER), Updates.set(RBAC.SCOPE_ROLE_MAPPING, mapping));
        RBACDao.instance.insertOne(new RBAC(MEMBER, null, OTHER_ACCOUNT, mapping));
        RbacCacheVersionDao.accessChanged(ACCOUNT_ID);
        RbacCacheVersionDao.accessChanged(OTHER_ACCOUNT);
    }

    @Test
    public void aChangedRoleCancelsTheDownloadEvenIfItIsGivenBack() {
        String jobId = start(THREAT_ENGINEER_ALL);
        setRole(THREAT_ENGINEER_ALL, "GUEST");
        assertRefused(action(THREAT_ENGINEER_ALL, jobId), "Your access changed");
        assertPrinterPolled(0);
        setRole(THREAT_ENGINEER_ALL, "THREAT_ENGINEER");
        assertRefused(action(THREAT_ENGINEER_ALL, jobId), UNKNOWN);
        assertDownloads(THREAT_ENGINEER_ALL, start(THREAT_ENGINEER_ALL));
    }

    @Test
    public void losingTheProductCancelsTheDownload() {
        String jobId = start(MEMBER);
        setRole(MEMBER, "NO_ACCESS");
        assertRefused(action(MEMBER, jobId), "not available");
        setRole(MEMBER, "MEMBER");
        assertRefused(action(MEMBER, jobId), UNKNOWN);
        assertPrinterPolled(0);
    }

    @Test
    public void expiredAccessCannotFetchThePdf() {
        String jobId = start(MEMBER);
        RBACDao.instance.updateOneNoUpsert(Filters.eq(RBAC.USER_ID, MEMBER),
                Updates.set(RBAC.ACCESS_EXPIRES_AT, Context.now() - 1));
        RbacCacheVersionDao.accessChanged(ACCOUNT_ID);
        assertFalse(canView(MEMBER));
        assertRefused(action(MEMBER, jobId), "not available");
        assertPrinterPolled(0);
    }

    private static void setOverrides(String customRole, Map<String, String> overrides) {
        CustomRoleDao.instance.updateOneNoUpsert(Filters.eq(CustomRole._NAME, customRole),
                Updates.set(CustomRole.PERMISSION_OVERRIDES, overrides));
        RbacCacheVersionDao.accessChanged(ACCOUNT_ID);
    }

    private static String access(int userId, Feature feature) {
        User user = UsersDao.instance.findOne(Filters.eq("_id", userId));
        return UserPermissionsAction.featureAccess(user, ACCOUNT_ID).get(feature.name());
    }

    @Test
    public void aGuestBasedRoleWithGuardrailsAddedDownloadsUntilTheyAreRemoved() {
        setRole(MEMBER, "GUEST");
        assertEquals("NO_ACCESS", access(MEMBER, Feature.THREAT_PROTECTION));
        insertCustomRole("GUARDRAIL_GUEST", "GUEST");
        setOverrides("GUARDRAIL_GUEST",
                Collections.singletonMap(Feature.THREAT_PROTECTION.name(), ReadWriteAccess.READ.name()));
        setRole(MEMBER, "GUARDRAIL_GUEST");

        assertEquals("READ", access(MEMBER, Feature.THREAT_PROTECTION));
        assertDownloads(MEMBER, start(MEMBER));
        String jobId = start(MEMBER);
        setOverrides("GUARDRAIL_GUEST", Collections.emptyMap());
        assertRefused(action(MEMBER, jobId), "Your access changed");
    }

    @Test
    public void changedCustomRolePermissionsOrCollectionsCancelTheDownload() {
        String jobId = start(TEAM_A_MEMBER);
        CustomRoleDao.instance.updateOneNoUpsert(Filters.eq(CustomRole._NAME, "TEAM_A_MEMBER"),
                Updates.set(CustomRole.API_COLLECTIONS_ID, Arrays.asList(1)));
        RbacCacheVersionDao.accessChanged(ACCOUNT_ID);
        assertRefused(action(TEAM_A_MEMBER, jobId), "Your access changed");

        jobId = start(TEAM_A_MEMBER);
        setOverrides("TEAM_A_MEMBER", Collections.singletonMap(Feature.ISSUES.name(), ReadWriteAccess.NO_ACCESS.name()));
        assertRefused(action(TEAM_A_MEMBER, jobId), "Your access changed");
        assertPrinterPolled(0);
    }

    @Test
    public void someoneRemovedFromTheAccountCannotUseAnOldSession() {
        String jobId = start(MEMBER);
        WeeklyReportAction oldSession = action(MEMBER, jobId);
        WeeklyReportAction newDownload = action(MEMBER, null);
        UsersDao.instance.updateOneNoUpsert(Filters.eq("_id", MEMBER), Updates.unset(User.ACCOUNTS + "." + ACCOUNT_ID));
        assertRefused(oldSession, "Your access changed");
        assertRefused(newDownload, "Could not start the PDF");
        assertPrinterPolled(0);
    }

    @Test
    public void aChangeWhileThePrinterAnswersWithholdsThePdf() {
        String jobId = start(THREAT_ENGINEER_ALL);
        printer.when(() -> PDFDownloadService.pollWeeklyJob(eq(jobId), anyString(), anyLong())).thenAnswer(call -> {
            setRole(THREAT_ENGINEER_ALL, "GUEST");
            return JsonNodeFactory.instance.objectNode().put("status", "COMPLETED").put("base64PDF", "pdf");
        });
        WeeklyReportAction action = action(THREAT_ENGINEER_ALL, jobId);
        assertRefused(action, "Your access changed");
        assertNull(action.getStatus());
        assertTrue(saved().isEmpty());
    }

    @Test
    public void someoneElsesChangeDoesNotCancelTheDownload() {
        String jobId = start(MEMBER);
        setRole(ADMIN, "GUEST");
        assertDownloads(MEMBER, jobId);
    }

    @Test
    public void aSecondInstanceWithColdCachesServesTheSameJob() {
        String jobId = start(TEAM_A_MEMBER);
        RBACDao.clearAccountCache(ACCOUNT_ID);
        CustomRoleDao.clearRoleCache();
        UsersCollectionsList.deleteAccountCollectionIdsFromCache(ACCOUNT_ID);
        assertDownloads(TEAM_A_MEMBER, jobId);
    }

    @Test
    public void aRefusedPrintLeavesNoRecord() {
        printer.when(() -> PDFDownloadService.startWeeklyDownload(anyString(), anyString(), any())).thenThrow(new RuntimeException());
        assertRefused(action(MEMBER, null), "Could not start the PDF");
        assertEquals(0, WeeklyReportPdfJobDao.instance.getMCollection().countDocuments());
    }

    @Test
    public void withoutTheRbacAddOnNoAccessIsStillBlocked() {
        try (MockedStatic<UsageMetricCalculator> usage = mockStatic(UsageMetricCalculator.class)) {
            usage.when(() -> UsageMetricCalculator.isRbacFeatureAvailable(anyInt())).thenReturn(false);
            assertTrue(canView(MEMBER));
            User member = UsersDao.instance.findOne(Filters.eq("_id", MEMBER));
            assertEquals("READ_WRITE", UserPermissionsAction.featureAccess(member, ACCOUNT_ID).get(Feature.THREAT_PROTECTION.name()));
            setRole(MEMBER, "NO_ACCESS");
            assertFalse(canView(MEMBER));
        }
    }

    @Test
    public void theFingerprintIsStableWhileAccessIsUnchanged() {
        User member = UsersDao.instance.findOne(Filters.eq("_id", TEAM_A_MEMBER));
        assertEquals(WeeklyReportPolicy.accessFingerprint(member, ACCOUNT_ID), WeeklyReportPolicy.accessFingerprint(member, ACCOUNT_ID));
    }
}
