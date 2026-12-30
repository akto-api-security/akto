package com.akto.utils.crons;

import com.akto.action.PDFDownloadService;
import com.akto.dao.MCollection;
import com.akto.dao.RBACDao;
import com.akto.dao.RbacCacheVersionDao;
import com.akto.notifications.email.SendgridEmail;
import com.akto.utils.weekly_report.WeeklyReportEmail;
import com.sendgrid.Response;
import com.sendgrid.helpers.mail.Mail;
import com.akto.dao.context.Context;
import com.akto.dto.Account;
import com.akto.dto.Config.WeeklyReportConfig;
import com.akto.dto.RBAC;
import com.akto.dto.User;
import com.akto.dto.UserAccountEntry;
import com.akto.dto.reports.WeeklyReport;
import com.akto.dto.reports.WeeklyReportSchedule;
import com.akto.utils.ReportRenderToken;
import com.akto.utils.JWT;
import com.akto.onprem.Constants;
import com.akto.utils.weekly_report.WeeklyReportCategory;
import com.akto.utils.weekly_report.WeeklyReportLog;
import com.akto.utils.weekly_report.WeeklyReportPolicy;
import com.akto.utils.weekly_report.WeeklyReportStore;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.result.UpdateResult;
import org.bson.BsonDocument;
import org.bson.BsonDocumentReader;
import org.bson.codecs.DecoderContext;
import org.bson.codecs.configuration.CodecRegistries;
import org.bson.codecs.pojo.PojoCodecProvider;
import org.bson.conversions.Bson;
import org.junit.Test;
import org.mockito.MockedStatic;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

public class TestWeeklyReportModes {
    private static int time(String iso) { return (int) Instant.parse(iso).getEpochSecond(); }

    private static WeeklyReportSchedule row(WeeklyReportCategory category) {
        WeeklyReportSchedule row = new WeeklyReportSchedule();
        row.setId("123_" + category.name());
        row.setCategory(category.name());
        row.setAccountId(123);
        row.setEnabled(true);
        row.setNextRunAt(100);
        row.setTest(new WeeklyReportSchedule.TestRun());
        row.getTest().setNextRunAt(200);
        return row;
    }

    @Test
    public void plainMongoDocumentsAndExistingConfigsDecodeWithSafeDefaults() {
        var registry = CodecRegistries.fromRegistries(MongoClientSettings.getDefaultCodecRegistry(),
                CodecRegistries.fromProviders(PojoCodecProvider.builder().automatic(true).build()));
        var codec = registry.get(WeeklyReportConfig.class);
        var config = codec.decode(new BsonDocumentReader(BsonDocument.parse("{_id:'WEEKLY_REPORT',hour:{API:11}}")),
                DecoderContext.builder().build());
        assertTrue(config.isEnabled());
        assertFalse(config.isWhitelistEnabled());
        assertEquals(11, (int) config.getHour().get("API"));
        assertEquals(5, config.getTestDayOfWeek());
        var test = codec.decode(new BsonDocumentReader(BsonDocument.parse(
                "{enabled:false, whitelistEnabled:true, whitelistedEmail:'tester', testHour:{API:18}}")),
                DecoderContext.builder().build());
        assertTrue(test.isWhitelistEnabled());
        assertFalse(test.isEnabled());
        assertEquals("tester", test.getWhitelistedEmail());
        assertEquals(18, WeeklyReportExecution.testHour(test, WeeklyReportCategory.API));
        var row = registry.get(WeeklyReportSchedule.class).decode(new BsonDocumentReader(BsonDocument.parse(
                "{_id:'123_API', enabled:true, nextRunAt:9, test:{nextRunAt:12,failedAttempts:1,claimId:'owner'}}")),
                DecoderContext.builder().build());
        assertEquals(9, row.getNextRunAt());
        assertEquals(12, row.getTest().getNextRunAt());
        assertEquals(1, row.getTest().getFailedAttempts());
    }

    @Test
    public void emailSwitchIsIndependentOfVisibilityAndLocalTestLaunchCannotDeliverNormalMail() {
        User tester = new User();
        tester.setLogin("tester");
        User other = new User();
        other.setLogin("other");
        WeeklyReportConfig c = new WeeklyReportConfig();
        for (boolean enabled : new boolean[]{false, true}) {
            for (boolean whitelist : new boolean[]{false, true}) {
                c.setEnabled(enabled);
                c.setWhitelistEnabled(whitelist);
                c.setWhitelistedEmail("tester");
                assertTrue(WeeklyReportPolicy.permits(c, tester));
                assertEquals(!whitelist, WeeklyReportPolicy.permits(c, other));
                assertEquals(enabled, WeeklyReportPolicy.canSchedule(c, false, null));
                assertEquals(enabled && whitelist, WeeklyReportPolicy.canSchedule(c, true, "test"));
                assertFalse(WeeklyReportPolicy.canSchedule(c, true, null));
            }
        }
        c.setWhitelistedEmail("  ");
        assertFalse(WeeklyReportPolicy.permits(c, tester));
        assertFalse(WeeklyReportPolicy.permits(c, null));
        assertFalse(WeeklyReportPolicy.member(tester, 123));
        tester.setAccounts(Collections.singletonMap("123", new UserAccountEntry(123)));
        assertTrue(WeeklyReportPolicy.member(tester, 123));
        assertFalse(WeeklyReportPolicy.member(tester, 124));
    }

    private static User tester(int id, String login, int... accounts) {
        User user = new User();
        user.setId(id);
        user.setLogin(login);
        user.setName(login);
        user.setAccounts(new HashMap<>());
        for (int account : accounts) user.getAccounts().put(String.valueOf(account), new UserAccountEntry(account));
        return user;
    }

    @Test
    public void multipleLoginsOverrideLegacyEvenWhenEmptyAndNeverFallBackToAllAdmins() {
        var registry = CodecRegistries.fromRegistries(MongoClientSettings.getDefaultCodecRegistry(),
                CodecRegistries.fromProviders(PojoCodecProvider.builder().automatic(true).build()));
        var config = registry.get(WeeklyReportConfig.class).decode(new BsonDocumentReader(BsonDocument.parse(
                "{whitelistEnabled:true, whitelistedEmail:'old', whitelistedEmails:[' Alpha ','alpha',null,' ','beta']}")),
                DecoderContext.builder().build());
        User first = tester(1, "alpha", 123);
        User second = tester(2, "BETA", 123);
        assertTrue(WeeklyReportPolicy.permits(config, first));
        assertTrue(WeeklyReportPolicy.permits(config, second));
        assertFalse(WeeklyReportPolicy.permits(config, tester(3, "old", 123)));
        config.setWhitelistedEmails(List.of("beta"));
        assertFalse(WeeklyReportPolicy.permits(config, first));
        assertTrue(WeeklyReportPolicy.permits(config, second));
        config.setWhitelistedEmails(List.of());
        assertFalse(WeeklyReportPolicy.permits(config, tester(3, "old", 123)));
        assertTrue(WeeklyReportSchedules.testers(config).isEmpty());
        assertTrue(WeeklyReportSchedules.due(123, Collections.emptySet()).isEmpty());
        config.setWhitelistEnabled(false);
        assertTrue(WeeklyReportPolicy.permits(config, first));
    }

    @Test
    public void testersAreScopedToEachAccountAndProductAndAmbiguousLoginsAreSkipped() {
        User first = tester(5, "first", 123, 456);
        User second = tester(2, "second", 123);
        User third = tester(7, "third", 456);
        var accounts = WeeklyReportSchedules.groupTesters(List.of(first, second, third,
                tester(3, "ambiguous", 123), tester(4, "Ambiguous", 123), tester(6, "none")));
        assertEquals(java.util.Set.of(123, 456), accounts.keySet());
        assertEquals(java.util.Set.of(first, second), java.util.Set.copyOf(accounts.get(123)));
        assertEquals(java.util.Set.of(first, third), java.util.Set.copyOf(accounts.get(456)));
        try (var cache = mockStatic(RbacCacheVersionDao.class); var roles = mockStatic(RBACDao.class)) {
            roles.when(() -> RBACDao.getCurrentRoleForUser(5, 123)).thenReturn(RBAC.Role.ADMIN);
            roles.when(() -> RBACDao.getCurrentRoleForUser(2, 123)).thenAnswer(call ->
                    Context.contextSource.get() == WeeklyReportCategory.API.getContextSource() ? RBAC.Role.ADMIN : RBAC.Role.MEMBER);
            for (WeeklyReportCategory category : WeeklyReportCategory.values()) {
                Context.contextSource.set(category.getContextSource());
                var admins = WeeklyReportSchedules.recipients(123, category, List.of(), accounts.get(123));
                assertEquals(category == WeeklyReportCategory.API ? java.util.Set.of(first, second) : java.util.Set.of(first),
                        java.util.Set.copyOf(admins));
                assertTrue(WeeklyReportSchedules.recipients(456, category, List.of(), accounts.get(456)).isEmpty());
                assertTrue(WeeklyReportSchedules.recipients(123, category, List.of(new RBAC(5, "ADMIN", 123)), List.of()).isEmpty());
            }
        } finally {
            Context.resetContextThreadLocals();
        }
    }

    @Test
    public void changingTesterOrderPreservesOverridesAndExistingSingleUserKeys() {
        var config = new WeeklyReportConfig();
        User first = tester(5, "first", 123);
        User second = tester(2, "second", 123);
        for (WeeklyReportCategory category : WeeklyReportCategory.values()) {
            var single = WeeklyReportExecution.testKey(config, category, List.of(first));
            assertEquals("5/Asia/Kolkata/5/" + category.defaultTestHour(), single);
            var both = WeeklyReportExecution.testKey(config, category, List.of(first, second));
            assertNotEquals(single, both);
            assertEquals(both, WeeklyReportExecution.testKey(config, category, List.of(second, first, second)));
        }
    }

    @Test
    public void testFridayDoesNotMoveMondayOrOverrideProductionSettings() {
        Account account = new Account();
        account.setTimezone("US/Pacific");
        WeeklyReportConfig cfg = new WeeklyReportConfig();
        int friday = time("2026-12-18T11:30:00Z");
        int monday = time("2026-12-21T16:00:00Z");
        for (WeeklyReportCategory category : WeeklyReportCategory.values()) {
            int offset = (category.getHour() - 8) * 3600;
            WeeklyReportSchedule row = row(category);
            row.setLastRunAt(time("2026-12-14T16:00:00Z") + offset);
            int testAt = WeeklyReportExecution.nextTest(cfg, category, friday);
            assertEquals(time("2026-12-18T13:30:00Z") + offset, testAt);
            assertEquals(testAt + 7 * 86400, WeeklyReportExecution.nextTest(cfg, category, testAt));
            row.getTest().setLastRunAt(testAt);
            assertEquals(monday + offset, WeeklyReportCron.nextRunAt(row, account, cfg, testAt, row.getLastRunAt()));
            assertEquals(monday + offset + 7 * 86400, WeeklyReportCron.nextRunAt(row, account, cfg, testAt, testAt));
            cfg.getTestHour().put(category.name(), 22);
            assertEquals(time("2026-12-18T16:30:00Z"), WeeklyReportExecution.nextTest(cfg, category, friday));
        }
    }

    @Test
    public void categoryRolesAreIndependentAndExpiredOrRemovedAccessIsExcluded() {
        Map<String, String> roles = new HashMap<>();
        roles.put("API", "ADMIN");
        roles.put("AGENTIC", "MEMBER");
        RBAC apiOnly = new RBAC(1, "ADMIN", 123, roles);
        RBAC atlas = new RBAC(2, "ADMIN", 123, Collections.singletonMap("ENDPOINT", "ADMIN"));
        RBAC expired = new RBAC(3, "ADMIN", 123);
        expired.setAccessExpiresAt(Context.now() - 1);
        RBAC legacy = new RBAC(4, "ADMIN", 123);
        List<RBAC> all = Arrays.asList(apiOnly, atlas, expired, legacy, new RBAC(5, "ADMIN", 432), apiOnly);
        assertEquals(java.util.Set.of(1, 4), WeeklyReportSchedules.adminIds(123, WeeklyReportCategory.API, all));
        assertEquals(java.util.Set.of(2, 4), WeeklyReportSchedules.adminIds(123, WeeklyReportCategory.ENDPOINT, all));
        assertEquals(java.util.Set.of(4), WeeklyReportSchedules.adminIds(123, WeeklyReportCategory.AGENTIC, all));
    }

    @Test
    public void eachScheduledPdfUsesItsOwnProductAndTheTestersAccessAndRechecksBeforeSend() throws Exception {
        var cron = spy(new WeeklyReportCron());
        var users = List.of(tester(1, "first", 123), tester(2, "second", 123));
        var sender = mock(SendgridEmail.class, CALLS_REAL_METHODS);
        Response accepted = new Response();
        accepted.setStatusCode(202);
        doReturn(accepted).when(sender).send(any(Mail.class));
        try (var tokens = mockStatic(ReportRenderToken.class);
             var printer = mockStatic(PDFDownloadService.class);
             var store = mockStatic(WeeklyReportStore.class);
             var mail = mockStatic(SendgridEmail.class)) {
            mail.when(SendgridEmail::getInstance).thenReturn(sender);
            for (WeeklyReportCategory category : WeeklyReportCategory.values()) {
                var execution = new WeeklyReportExecution(row(category), users);
                var report = new WeeklyReportEmail.Report(category, "Test account", java.time.LocalDate.of(2026, 12, 7),
                        "https://dashboard.test" + category.getDashboardPath());
                String url = WeeklyReportCron.reportUrl(category, report.weekStart);
                assertTrue(url.endsWith(category.getReportPath() + "?category=" + category.name() + "&week=2026-12-07"));
                for (User user : users) {
                    String token = category.name() + user.getId();
                    tokens.when(() -> ReportRenderToken.create(user.getLogin(), 123, category.name())).thenReturn(token);
                    printer.when(() -> PDFDownloadService.renderReportPdf(url, token, 300)).thenReturn("JVBERg==");
                    doReturn(true, false).when(cron).stillAllowed(execution, user, 123, category);
                    assertTrue(cron.sendTo(execution, report, user, 123));
                    printer.verify(() -> PDFDownloadService.renderReportPdf(url, token, 300));
                    assertFalse(cron.sendTo(execution, report, user, 123));
                    // Only the email that was sent is saved
                    store.verify(() -> WeeklyReportStore.save(anyString(), eq(user.getId()), eq(category), eq("2026-12-07"),
                            eq(WeeklyReport.Source.EMAIL), eq("JVBERg==")));
                    var captured = org.mockito.ArgumentCaptor.forClass(Mail.class);
                    verify(sender).send(captured.capture());
                    Mail message = captured.getValue();
                    assertEquals(1, message.getPersonalization().size());
                    var envelope = message.getPersonalization().get(0);
                    assertEquals(1, envelope.getTos().size());
                    assertEquals(user.getLogin(), envelope.getTos().get(0).getEmail());
                    assertTrue(envelope.getSubject().contains(category.getProductName()));
                    assertTrue(message.getAttachments().stream().anyMatch(attachment -> "application/pdf".equals(attachment.getType())
                            && attachment.getFilename().contains(category.getProductName().replace(' ', '-'))
                            && "JVBERg==".equals(attachment.getContent())));
                    clearInvocations(sender);
                }
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void rejectedEmailsAreNotSavedAndAFailedSaveDoesNotFailTheEmail() throws Exception {
        var cron = spy(new WeeklyReportCron());
        var category = WeeklyReportCategory.API;
        User user = tester(1, "first", 123);
        var execution = new WeeklyReportExecution(row(category), List.of(user));
        var report = new WeeklyReportEmail.Report(category, "Test account", java.time.LocalDate.of(2026, 12, 7), "https://dashboard.test");
        doReturn(true).when(cron).stillAllowed(execution, user, 123, category);
        var sender = mock(SendgridEmail.class, CALLS_REAL_METHODS);
        Response response = new Response();
        doReturn(response).when(sender).send(any(Mail.class));
        var collection = (MongoCollection<WeeklyReport>) mock(MongoCollection.class, call -> {
            throw new IllegalStateException("Mongo is down");
        });
        Context.accountId.set(123);
        try (var tokens = mockStatic(ReportRenderToken.class);
             var printer = mockStatic(PDFDownloadService.class);
             var mail = mockStatic(SendgridEmail.class);
             var logs = mockStatic(WeeklyReportLog.class);
             var mongo = mockStatic(MCollection.class, CALLS_REAL_METHODS)) {
            mail.when(SendgridEmail::getInstance).thenReturn(sender);
            printer.when(() -> PDFDownloadService.renderReportPdf(any(), any(), anyInt())).thenReturn("JVBERg==");
            mongo.when(() -> MCollection.getMCollection("123", "weekly_reports", WeeklyReport.class)).thenReturn(collection);

            response.setStatusCode(400);
            assertThrows(WeeklyReportLog.Failure.class, () -> cron.sendTo(execution, report, user, 123));
            verifyNoInteractions(collection);

            response.setStatusCode(202);
            assertTrue(cron.sendTo(execution, report, user, 123));
            logs.verify(() -> WeeklyReportLog.job(anyString(), eq("SCHEDULED"), eq("SAVE"), eq("FAILED"), anyLong(), any()));
        } finally {
            Context.resetContextThreadLocals();
        }
    }

    @Test
    public void signedTokensCarryOneProductAndCannotBeUsedForInteractiveLogin() throws Exception {
        var generator = java.security.KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        // Isolate the signing-key provider's static initialization from configured data stores.
        try (var db = mockStatic(MCollection.class); var keys = mockStatic(Constants.class)) {
            keys.when(Constants::getPrivateKey).thenReturn(pair.getPrivate().getEncoded());
            keys.when(Constants::getPublicKey).thenReturn(pair.getPublic().getEncoded());
            for (WeeklyReportCategory category : WeeklyReportCategory.values()) {
                String token = ReportRenderToken.create("tester", 123, category.name());
                var claims = ReportRenderToken.verify(token);
                assertNotNull(claims);
                assertEquals("tester", claims.get("username"));
                assertEquals(123, claims.get("accountId"));
                assertEquals(category, ReportRenderToken.categoryFromClaim(claims.get("contextSource")));
                assertEquals(600000L, claims.getExpiration().getTime() - claims.getIssuedAt().getTime());
                try {
                    JWT.parseJwt(token, "");
                    fail("A weekly token must not authenticate an interactive session");
                } catch (io.jsonwebtoken.JwtException expected) {
                    assertTrue(expected.getMessage().contains("report route"));
                }
            }
        }
    }

    @Test
    public void tokenRoutesCannotCrossProducts() {
        for (WeeklyReportCategory category : WeeklyReportCategory.values()) {
            for (WeeklyReportCategory target : WeeklyReportCategory.values()) {
                assertEquals(category == target, ReportRenderToken.isAllowedPath(target.getReportPath(), category.getContextSource()));
            }
            assertTrue(ReportRenderToken.isAllowedPath("/api/weeklyReportAccess", category.getContextSource()));
            assertFalse(ReportRenderToken.isAllowedPath("/api/downloadWeeklyReportPdf", category.getContextSource()));
            assertFalse(ReportRenderToken.isAllowedPath("/dashboard/accessToken", category.getContextSource()));
            for (String method : Arrays.asList("fetchPostureSnapshot", "fetchEndpointsCount", "getSingleEndpoint",
                    "fetchRecentParams", "loadRecentEndpoints", "fetchSensitiveParamsForEndpoints")) {
                assertEquals(category == WeeklyReportCategory.API,
                        ReportRenderToken.isAllowedPath("/api/" + method, category.getContextSource()));
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void claimsRetriesAndFinalResultsStayInTheirOwnNamespace() {
        var collection = (MongoCollection<WeeklyReportSchedule>) mock(MongoCollection.class);
        try (MockedStatic<MCollection> mongo = mockStatic(MCollection.class, CALLS_REAL_METHODS)) {
            mongo.when(() -> MCollection.getMCollection(anyString(), eq("weekly_report_schedules"), eq(WeeklyReportSchedule.class)))
                    .thenReturn(collection);
            for (boolean testing : new boolean[]{true, false}) {
                var row = row(WeeklyReportCategory.API);
                row.setFailedAttempts(2);
                row.getTest().setFailedAttempts(1);
                var run = new WeeklyReportExecution(row, testing);
                assertEquals(testing ? 1 : 2, run.attempts);
                assertEquals(testing ? 200 : 100, run.dueAt);
                assertFalse(run.claim(99));
                String prefix = testing ? "test." : "";
                when(collection.updateOne(any(Bson.class), any(Bson.class))).thenAnswer(call -> {
                    BsonDocument filter = call.getArgument(0, Bson.class).toBsonDocument();
                    BsonDocument update = call.getArgument(1, Bson.class).toBsonDocument();
                    assertTrue(filter.toJson().contains("enabled"));
                    assertTrue(filter.toJson().contains(prefix + "nextRunAt") || filter.toJson().contains(prefix + "claimId"));
                    update.values().forEach(op -> op.asDocument().keySet().forEach(field ->
                            assertEquals(testing, field.startsWith("test."))));
                    return UpdateResult.acknowledged(1, 1L, null);
                });
                assertTrue(run.claim(250));
                assertTrue(run.renew(270));
                assertTrue(run.retry(300, "timeout"));
                assertTrue(run.finish(270, 800, WeeklyReportSchedule.Status.SENT, null, 1));
                reset(collection);
            }
        }
    }
}
