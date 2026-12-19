package com.akto.action.skill_validation_v3;

import com.akto.action.SkillValidationV2Action;
import com.akto.action.skill_validation_v3.SkillPublisher.SkillRef;
import com.akto.action.skill_validation_v3.SkillVersionService.Version;
import com.akto.dao.AgentSkillsDao;
import com.akto.dao.context.Context;
import com.akto.data_actor.DbLayer;
import com.akto.dto.AgentSkill;
import com.akto.dto.AgentSkill.BlobUploadStatus;
import com.akto.utils.MongoBasedTest;
import com.mongodb.client.model.Filters;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bson.Document;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

public class SkillVersionServiceTest extends MongoBasedTest {
    private static final AgentSkillsDao dao = AgentSkillsDao.instance;
    private static final String HOST = "dev-mac-ab123456.ai-agent.claude";
    private static final String PATH = "/Users/alice/.claude/skills/pdf/SKILL.md";
    private final Map<String, byte[]> blobs = new ConcurrentHashMap<>();
    private final AtomicInteger uploads = new AtomicInteger();
    private final SkillVersionService unavailable = new SkillVersionService((name, bytes) -> {
        throw new IllegalStateException("unavailable");
    });
    private final SkillVersionService service = new SkillVersionService((name, bytes) -> {
        uploads.incrementAndGet();
        blobs.putIfAbsent(name, bytes);
    });

    @Before
    public void clearSkills() {
        Context.accountId.set(ACCOUNT_ID);
        dao.getMCollection().deleteMany(Filters.empty());
    }

    private SkillRef skill(String content, String description, String host, String path) {
        return new SkillRef("pdf", description, content, "claude", "claude", path, host,
                Context.accountId.get(), "not-stored");
    }

    private SkillRef skill(String content) {
        return skill(content, "PDF helpers", HOST, PATH);
    }

    private AgentSkill read(Version version) {
        return dao.findOne(Filters.eq("_id", version.installationId()));
    }

    private static SkillReferencedFile script(String path, String hash) {
        SkillReferencedFile file = new SkillReferencedFile(path, "redacted script excerpt");
        file.setSha256(hash);
        file.setVia(PATH);
        file.setDepth(1);
        file.setTruncated(true);
        return file;
    }

    @Test
    public void editsAndRollbacksKeepPreviousBodiesAndChronologicalVersions() {
        Version first = service.record(skill("first"), null, null);
        assertEquals(0, first.version());
        AgentSkill initial = read(first);
        assertEquals("dev-mac-ab123456", initial.getDeviceLabel());
        assertEquals("~/.claude/skills/pdf/SKILL.md", initial.getFilePath());
        assertTrue(initial.getVersionHistory().isEmpty());
        assertEquals(first, service.record(skill("first"), null, null));
        assertEquals(1, uploads.get());

        Version edited = service.record(skill("edited"), null, null);
        assertEquals(1, edited.version());
        Version rollback = service.record(skill("first"), null, null);
        AgentSkill current = read(rollback);
        assertEquals(2, current.getVersion());
        assertEquals(first.contentHash(), current.getContentHash());
        assertEquals(initial.getBlobName(), current.getBlobName());
        assertEquals(initial.getFirstSeen(), current.getFirstSeen());
        assertEquals(2, blobs.size());
        List<AgentSkill.Revision> history = current.getVersionHistory();
        assertEquals(2, history.size());
        assertEquals(0, history.get(0).getVersion());
        assertEquals(1, history.get(1).getVersion());
        assertEquals(initial.getLastModified(), history.get(0).getCreatedAt());
        assertArrayEquals("first".getBytes(StandardCharsets.UTF_8), blobs.get(history.get(0).getBlobName()));
        assertArrayEquals("edited".getBytes(StandardCharsets.UTF_8), blobs.get(history.get(1).getBlobName()));
        assertEquals(1, dao.getMCollection().countDocuments());
    }

    @Test
    public void scriptAndDescriptionChangesKeepMetadataOnlyOnCurrentVersion() {
        SkillReferencedFile a = script("~/.claude/skills/pdf/scripts/a.py", "a".repeat(64));
        SkillReferencedFile b = script("scripts/b.py", "b".repeat(64));
        Version first = service.record(skill("body"), List.of(b, a), true);
        assertEquals(first, service.record(skill("body"), List.of(a, b), true));
        assertEquals(first, service.record(skill("body"), null, null));
        assertEquals(first, service.record(skill("body"), List.of(b), false));
        AgentSkill original = read(first);
        assertEquals("PDF helpers", original.getSkillDescription());
        assertEquals("a.py", original.getReferencedFiles().get(0).getFileName());
        assertEquals("scripts/a.py", original.getReferencedFiles().get(0).getPath());
        assertEquals("SKILL.md", original.getReferencedFiles().get(0).getVia());
        assertEquals("b".repeat(64), original.getReferencedFiles().get(1).getSha256());

        b.setSha256("c".repeat(64)); // full file changed, transmitted excerpt identical
        assertEquals(1, service.record(skill("body"), List.of(b), false).version());
        assertEquals("c".repeat(64), read(first).getReferencedFiles().get(1).getSha256());
        SkillRef renamed = skill("body", "updated description", HOST, PATH);
        assertEquals(2, service.record(renamed, List.of(a, b), true).version());
        Version removed = service.record(renamed, null, true);
        assertEquals(3, removed.version());
        AgentSkill current = read(removed);
        assertTrue(current.getReferencedFiles().isEmpty());
        assertEquals("updated description", current.getSkillDescription());
        assertEquals(1, uploads.get());
        Document stored = dao.getMCollection().withDocumentClass(Document.class).find().first();
        List<Document> history = stored.getList("versionHistory", Document.class);
        assertEquals(3, history.size());
        for (Document revision : history) {
            assertEquals(Set.of("version", "blobName", "createdAt"), revision.keySet());
            assertEquals(original.getBlobName(), revision.getString("blobName"));
        }
        String json = stored.toJson();
        assertFalse(json.contains("redacted script excerpt"));
        assertFalse(json.contains("not-stored"));
        assertFalse(json.contains("\"body\""));
    }

    @Test
    public void devicesAndPathsHaveSeparateHistoriesAndOnlyShareBlobsWithinAnAccount() {
        Version original = service.record(skill("body"), null, null);
        Version otherDevice = service.record(skill("body", "PDF helpers", "other.ai-agent.claude", PATH), null, null);
        Version otherPath = service.record(skill("body", "PDF helpers", HOST, "/project/SKILL.md"), null, null);
        assertNotEquals(original.installationId(), otherDevice.installationId());
        assertNotEquals(original.installationId(), otherPath.installationId());
        assertEquals(3, dao.getMCollection().countDocuments());
        assertEquals(1, blobs.size());
        String firstBlob = read(original).getBlobName();
        SkillRef originalRequest = skill("body");
        try {
            Context.accountId.set(ACCOUNT_ID + 1);
            assertNull(service.record(originalRequest, null, null));
            Version separate = service.record(skill("body"), null, null);
            assertNotEquals(firstBlob, read(separate).getBlobName());
            assertEquals(2, blobs.size());
            assertEquals(1, dao.getMCollection().countDocuments());
        } finally {
            Context.accountId.set(ACCOUNT_ID);
        }
    }

    @Test
    public void failedFirstUploadSavesMetadataAndRetriesWithoutChangingVersion() {
        Version first = unavailable.record(skill("new"), null, null);
        assertEquals(0, first.version());
        AgentSkill failed = read(first);
        assertEquals("pdf", failed.getSkillName());
        assertEquals(first.contentHash(), failed.getContentHash());
        assertNull(failed.getBlobName());
        assertEquals(BlobUploadStatus.FAILED, failed.getBlobUploadStatus());
        assertEquals(first, unavailable.record(skill("new"), null, null));
        assertEquals(first, service.record(skill("new"), null, null));
        AgentSkill recovered = read(first);
        assertEquals(BlobUploadStatus.SUCCESS, recovered.getBlobUploadStatus());
        assertArrayEquals("new".getBytes(StandardCharsets.UTF_8), blobs.get(recovered.getBlobName()));
        assertEquals(failed.getLastModified(), recovered.getLastModified());
        assertTrue(recovered.getVersionHistory().isEmpty());
        assertEquals(1, dao.getMCollection().countDocuments());
        assertEquals(first, service.record(skill("new"), null, null));
        assertEquals(1, uploads.get());
    }

    @Test
    public void lateUploadFailureCannotUndoASuccessfulRetry() {
        Version first = unavailable.record(skill("body"), null, null);
        SkillVersionService lateFailure = new SkillVersionService((name, bytes) -> {
            assertEquals(first, service.record(skill("body"), null, null));
            throw new IllegalStateException("unavailable");
        });
        assertEquals(first, lateFailure.record(skill("body"), null, null));
        AgentSkill current = read(first);
        assertEquals(BlobUploadStatus.SUCCESS, current.getBlobUploadStatus());
        assertTrue(blobs.containsKey(current.getBlobName()));
        assertTrue(current.getVersionHistory().isEmpty());
    }

    @Test
    public void failedEditsKeepHistoryAndNeverPointAtThePreviousBody() {
        Version original = service.record(skill("old"), null, null);
        String previousBlob = read(original).getBlobName();
        Version edited = unavailable.record(skill("new"), null, null);
        assertEquals(1, edited.version());
        assertNull(read(edited).getBlobName());
        assertEquals(BlobUploadStatus.FAILED, read(edited).getBlobUploadStatus());
        Version latest = unavailable.record(skill("latest"), null, null);
        assertEquals(2, latest.version());
        assertEquals(latest, service.record(skill("latest"), null, null));
        AgentSkill recovered = read(latest);
        assertEquals(BlobUploadStatus.SUCCESS, recovered.getBlobUploadStatus());
        assertEquals(2, recovered.getVersionHistory().size());
        AgentSkill.Revision first = recovered.getVersionHistory().get(0);
        assertEquals(previousBlob, first.getBlobName());
        assertEquals(0, first.getVersion());
        AgentSkill.Revision second = recovered.getVersionHistory().get(1);
        assertEquals(edited.version(), second.getVersion());
        assertNull(second.getBlobName());
        Document stored = dao.getMCollection().withDocumentClass(Document.class).find().first();
        Document failed = stored.getList("versionHistory", Document.class).get(1);
        assertEquals(Set.of("version", "blobName", "createdAt"), failed.keySet());
        assertNull(failed.get("blobName"));
    }

    @Test
    public void cachedGatewayValidationRecordsChangesButDashboardRevalidationDoesNot() {
        Version initial = service.record(skill("body"), null, null);
        cacheAssessment("new description", "(none — the skill runs no other files, or none were collected)");
        SkillValidationV2Action gateway = new SkillValidationV2Action();
        gateway.setCollectionName(HOST);
        gateway.setAgentName("claude");
        gateway.setSkillName("pdf");
        gateway.setSkillDescription("new description");
        gateway.setSkillContent("body");
        gateway.setFilePath(PATH);
        assertEquals("SUCCESS", gateway.validateAndReportSkillV2());
        assertEquals(1, gateway.getValidationResult().get("skillVersion"));
        assertEquals(initial.installationId(), gateway.getValidationResult().get("skillInstallationId"));

        cacheAssessment("older description", SkillValidationV3Action.NO_FILES);
        SkillValidationV3Action dashboard = new SkillValidationV3Action();
        dashboard.setCollectionName(HOST);
        dashboard.setAgentName("claude");
        dashboard.setSkillName("pdf");
        dashboard.setSkillDescription("older description");
        dashboard.setSkillContent("body");
        dashboard.setFilePath(PATH);
        // A dashboard assessment (including a failed refresh) cannot change an installation.
        dashboard.validateSkillV3();
        AgentSkill current = read(initial);
        assertEquals(1, current.getVersion());
        assertEquals("new description", current.getSkillDescription());
        assertEquals(1, current.getVersionHistory().size());
    }

    private static void cacheAssessment(String description, String noFiles) {
        SkillValidationEngine.Request request = new SkillValidationEngine.Request("pdf", description, "body", PATH,
                null, noFiles, null, "[test]");
        String key = SkillValidationEngine.cacheKey(SkillValidationEngine.prepare(request).prompt);
        DbLayer.saveSkillValidationCache(key, Map.of("tags", List.of(), "malicious", Map.of("isMalicious", false)),
                SkillValidationEngine.currentModel(), SkillValidationEngine.CACHE_TTL_SECONDS);
    }

    @Test
    public void simultaneousIdenticalChangesAppendOnlyOnce() throws Exception {
        Version original = service.record(skill("one"), null, null);
        CyclicBarrier barrier = new CyclicBarrier(4);
        SkillVersionService concurrent = new SkillVersionService((name, bytes) -> {
            try {
                barrier.await(10, TimeUnit.SECONDS);
                blobs.putIfAbsent(name, bytes);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Version>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                results.add(pool.submit(() -> {
                    Context.accountId.set(ACCOUNT_ID);
                    return concurrent.record(skill("two"), null, null);
                }));
            }
            for (Future<Version> result : results) assertEquals(1, result.get(15, TimeUnit.SECONDS).version());
            assertEquals(1, read(original).getVersionHistory().size());
        } finally {
            pool.shutdownNow();
        }
    }
}
