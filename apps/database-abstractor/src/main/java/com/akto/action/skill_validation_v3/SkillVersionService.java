package com.akto.action.skill_validation_v3;

import com.akto.action.skill_validation_v3.SkillPublisher.SkillRef;
import com.akto.dao.AgentSkillsDao;
import com.akto.dao.context.Context;
import com.akto.dto.AgentSkill;
import com.akto.dto.AgentSkill.BlobUploadStatus;
import com.akto.dto.AgentSkill.Reference;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.utils.blob.AzureBlobClient;
import com.azure.storage.blob.models.BlobStorageException;
import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiConsumer;

/** Records gateway observations independently of the shared LLM assessment cache. */
public final class SkillVersionService {
    private static final LoggerMaker logger = new LoggerMaker(SkillVersionService.class, LogDb.DB_ABS);
    private static final Gson gson = new Gson();
    private static final AgentSkillsDao skills = AgentSkillsDao.instance;
    private static final int MAX_ATTEMPTS = 8;
    public static final SkillVersionService instance = new SkillVersionService(
            (name, body) -> AzureBlobClient.getInstance().uploadIfAbsent(name, body));

    public record Version(String installationId, int version, String contentHash) {}

    private final BiConsumer<String, byte[]> uploadIfAbsent;

    SkillVersionService(BiConsumer<String, byte[]> uploadIfAbsent) {
        this.uploadIfAbsent = uploadIfAbsent;
    }

    /** Storage is independent of validation. Never publish a version for an unsuccessful write. */
    public Version record(SkillRef skill, List<SkillReferencedFile> files, Boolean referencesComplete) {
        Integer account = Context.accountId.get();
        if (account == null || account <= 0 || account != skill.accountId || skill.collectionName.isBlank()) return null;
        try {
            return save(skill, files, referencesComplete);
        } catch (RuntimeException e) {
            logger.error("[SkillValidationV2] skill storage failed for account=" + account
                    + " skill=" + skill.skillName + " cause=" + e.getClass().getSimpleName());
            return null;
        }
    }

    private Version save(SkillRef skill, List<SkillReferencedFile> files, Boolean referencesComplete) {
        AgentSkill next = new AgentSkill();
        int separator = skill.collectionName.lastIndexOf(".ai-agent.");
        next.setDeviceLabel(separator > 0 ? skill.collectionName.substring(0, separator) : skill.collectionName);
        next.setCollectionName(skill.collectionName);
        next.setAgentName(skill.agentName);
        next.setSkillName(skill.skillName);
        next.setSkillDescription(skill.skillDescription);
        next.setFilePath(normalize(skill.filePath));
        next.setId(hashFields(List.of(skill.collectionName, skill.skillName, next.getFilePath())));
        byte[] body = skill.skillContent.getBytes(StandardCharsets.UTF_8);
        String bodyHash = sha256(body);
        next.setSkillContentHash(bodyHash);
        next.setVersionHistory(List.of());

        skills.ensureIndexes();
        boolean uploadAttempted = false;
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            AgentSkill current = skills.current(next.getId());
            List<Reference> refs = references(files, referencesComplete, next.getFilePath(), current);
            next.setReferencedFiles(refs);
            next.setContentHash(packageHash(skill.skillDescription, bodyHash, refs));
            boolean changed = current == null || !current.getContentHash().equals(next.getContentHash());
            // Reuse a confirmed blob, including one saved by a concurrent request.
            // A missing blob is retried once per gateway observation, even for an unchanged hash.
            if (current != null && bodyHash.equals(current.getSkillContentHash()) && current.getBlobName() != null) {
                next.setBlobName(current.getBlobName());
            } else if (!uploadAttempted && next.getBlobName() == null) {
                uploadAttempted = true;
                String blobName = skill.accountId + "/skills/content/" + bodyHash.substring(0, 2) + "/" + bodyHash;
                try {
                    uploadIfAbsent.accept(blobName, body);
                    next.setBlobName(blobName);
                } catch (RuntimeException e) {
                    String cause = e instanceof BlobStorageException azure
                            ? "HTTP " + azure.getStatusCode() + " " + azure.getErrorCode()
                            : e.getClass().getSimpleName();
                    logger.warn("[SkillValidationV2] Blob upload failed for skill={} cause={}. Saving metadata without a blob",
                            skill.skillName.replaceAll("\\p{Cntrl}", "_"), cause);
                }
            }
            next.setBlobUploadStatus(next.getBlobName() == null ? BlobUploadStatus.FAILED : BlobUploadStatus.SUCCESS);

            int now = Context.now();
            next.setVersion(current == null ? 0 : current.getVersion() + (changed ? 1 : 0));
            next.setFirstSeen(current == null ? now : current.getFirstSeen());
            next.setLastSeen(now);
            next.setLastModified(changed ? now : current.getLastModified());
            if (skills.save(current, next)) {
                return new Version(next.getId(), next.getVersion(), next.getContentHash());
            }
        }
        throw new IllegalStateException("Concurrent skill updates did not settle");
    }

    private static List<Reference> references(List<SkillReferencedFile> files, Boolean complete,
            String skillPath, AgentSkill current) {
        Map<String, Reference> byPath = new TreeMap<>();
        // Older gateways omit the array for an empty scan. Only a complete observation can
        // establish removal when no files were sent.
        if (current != null && (Boolean.FALSE.equals(complete) || (complete == null && files == null))) {
            for (Reference old : current.getReferencedFiles()) byPath.put(old.getPath(), old);
        }
        if (files == null) return new ArrayList<>(byPath.values());

        String folder = skillPath.substring(0, skillPath.lastIndexOf('/') + 1);
        for (SkillReferencedFile file : files) {
            if (file == null || file.getPath() == null || file.getPath().isBlank()) continue;
            String path = relativeTo(folder, file.getPath());
            Reference ref = new Reference();
            ref.setPath(path);
            ref.setFileName(path.substring(path.lastIndexOf('/') + 1));
            ref.setVia(relativeTo(folder, file.getVia()));
            ref.setDepth(file.getDepth());
            ref.setSize(file.getSize());
            ref.setOmitted(file.getOmitted());
            ref.setRedactions(file.getRedactions());
            ref.setTruncated(file.isTruncated());
            // The gateway hashes the original file before truncation and redaction.
            String digest = file.getSha256();
            if (digest != null && !digest.isBlank()) {
                ref.setSha256(digest.trim().toLowerCase(Locale.ROOT));
            } else if (file.getContent() != null) {
                ref.setSha256(sha256(file.getContent().getBytes(StandardCharsets.UTF_8)));
            }
            byPath.put(path, ref);
        }
        return new ArrayList<>(byPath.values());
    }

    private static String normalize(String path) {
        return SkillValidationEngine.homeRelative(SkillValidationEngine.normalizePath(path));
    }

    private static String relativeTo(String folder, String path) {
        String normalized = normalize(path);
        return normalized.startsWith(folder) ? normalized.substring(folder.length()) : normalized;
    }

    private static String packageHash(String description, String bodyHash, List<Reference> refs) {
        List<String> fields = new ArrayList<>();
        fields.add(description);
        fields.add(bodyHash);
        for (Reference ref : refs) {
            fields.add(ref.getPath());
            fields.add(ref.getSha256());
        }
        return hashFields(fields);
    }

    // Encode field boundaries unambiguously, even for names or paths containing separators.
    private static String hashFields(List<String> fields) {
        return sha256(gson.toJson(fields).getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
