package com.akto.dto;

import java.util.List;
import lombok.Getter;
import lombok.Setter;

/** Current installation on one device. The skill body lives in Azure, scripts are metadata only. */
@Getter
@Setter
public class AgentSkill {
    public enum BlobUploadStatus { SUCCESS, FAILED }

    private String id;
    private String deviceLabel;
    private String agentName;
    private String collectionName;
    private String filePath;
    private String skillName;
    private String skillDescription;
    private String skillContentHash;
    private String contentHash;
    private int version;
    private String blobName;
    private BlobUploadStatus blobUploadStatus;
    private List<Reference> referencedFiles;
    private int firstSeen;
    private int lastSeen;
    private int lastModified;

    private List<Revision> versionHistory;

    /** Past versions only. The blob name is null when the body was never uploaded. */
    @Getter
    @Setter
    public static class Revision {
        private int version;
        private String blobName;
        private int createdAt;
    }

    @Getter
    @Setter
    public static class Reference {
        private String fileName;
        private String path;
        private String via;
        private String sha256;
        private long size;
        private int depth;
        private boolean truncated;
        private int redactions;
        private String omitted;
    }
}
