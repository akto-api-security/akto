# Track skill versions per installation in Cyborg

Cyborg records the skills reported by the Gateway independently of the LLM assessment cache. Each account has one `agent_skills` collection. Each installation has one document containing its current metadata and a compact history. Azure Blob Storage holds the Markdown bodies.

## Request flow

```mermaid
flowchart TD
    G["Gateway sends POST /api/validateAndReportSkillV2"] --> V["Authenticate account and validate required fields"]
    V --> A["Update agent membership in api_collections"]
    A --> S["SkillVersionService computes installation ID and body hash"]
    S --> R["Read current agent_skills record without history"]
    R --> H["Normalize references and compare package hashes"]
    H --> B{"Body already has a confirmed blob?"}
    B -->|Yes| K["Reuse blobName"]
    B -->|No| U["Upload body to Azure if absent"]
    U -->|Success or already present| K
    U -->|Failure| F["Log warning and mark FAILED without a blob link"]
    K --> M["Save current metadata in agent_skills"]
    F --> M
    M -->|Conflicting write| R
    M -->|Saved| C{"Usable assessment in cache?"}
    M -->|Storage error| E["Log error and continue without version fields"]
    E --> C
    C -->|Yes| D["Record validation audit"]
    C -->|No| L["Run LLM validation"]
    L -->|Success| D
    L -->|Failure| X["Return validation error and keep saved version"]
    D --> O["Return V2 validation result"]
    D --> P["Publish skill asynchronously and report eligible threats"]
```

The authenticated account selects the MongoDB database and the Azure blob prefix. Versioning requires a nonblank `collectionName` and a matching account context. Dashboard V3 revalidation does not write installation history.

## What identifies a version?

| Field | Calculation and purpose |
| --- | --- |
| `_id` | SHA-256 of the JSON array containing the collection name, skill name and normalized home-relative path. A rename or move creates a separate installation when reported. |
| `deviceLabel` | The part of `collectionName` before `.ai-agent.`, or the full collection name if the separator is absent. Login profiles do not participate in identity. |
| `skillContentHash` | SHA-256 of the UTF-8 Markdown body received from the Gateway. This identifies the Azure object. |
| `contentHash` | SHA-256 of a JSON array containing the description, body hash and alternating reference paths and hashes, sorted by path. This determines whether to increment the version. |

The Gateway supplies the original script hash when available. Otherwise Cyborg hashes the supplied script content if present. Cyborg retains script metadata in MongoDB. The versioning service stores only the main skill body in Azure.

## Example MongoDB document

This synthetic example shows `12389.agent_skills` after one edit and a later unchanged scan. Timestamps are Unix seconds. The example omits MongoDB codec metadata and optional null fields.

```json
{
  "_id": "9af89cac970aca85ee281ee0ceb9a7697ea184ee5e6ac10bca6c0fa3998be97b",
  "collectionName": "dev-mac-ab123456.ai-agent.claude",
  "deviceLabel": "dev-mac-ab123456",
  "agentName": "claude",
  "skillName": "pdf",
  "filePath": "~/.claude/skills/pdf/SKILL.md",
  "skillDescription": "PDF helpers",
  "skillContentHash": "8f5dc9a5980fafef7d28b009a532beb6d10340458ec14b92d3a390903a6b7999",
  "contentHash": "6b10af913c8b5e005ffee41ace049b78d7110f97efae3d9f5c4981d3b5b61c1e",
  "version": 1,
  "blobName": "12389/skills/content/8f/8f5dc9a5980fafef7d28b009a532beb6d10340458ec14b92d3a390903a6b7999",
  "blobUploadStatus": "SUCCESS",
  "firstSeen": 1700000000,
  "lastModified": 1700000600,
  "lastSeen": 1700000900,
  "referencedFiles": [
    {
      "fileName": "example.py",
      "path": "scripts/example.py",
      "via": "SKILL.md",
      "depth": 1,
      "size": 10,
      "sha256": "58a44735ffdfa6b14977516ad6e6e642d477999cd361537028f2d6b99e07ad68",
      "truncated": false,
      "redactions": 0
    }
  ],
  "versionHistory": [
    {
      "version": 0,
      "blobName": "12389/skills/content/2f/2f1d779cc4767d33a23909073d5dd89145666f34c62e35046c6836626049097f",
      "createdAt": 1700000000
    }
  ]
}
```

## Writes and recovery

| Observation | Result |
| --- | --- |
| First report | Insert version 0 with an empty history. Set all three timestamps. |
| Same package | Advance `lastSeen` without adding history. Retry a previously missing blob when the Gateway sends the body again. |
| Edited package | Append the previous version, its blob location and its original `lastModified` as `createdAt`. Increment the version and replace the current metadata in the same MongoDB update. |
| Description or script change only | Advance the version when reported and reuse the existing body blob. |
| Rollback from A to B to A | Store versions 0, 1 and 2 in order. Version 2 can reuse the original blob for A. |
| Azure failure | Log a warning and save metadata with `FAILED` and no current blob link. An archived failed upload has `blobName: null`. A successful retry of an unchanged package preserves its version. |

Cyborg reads the current record from the primary and matches the previous ID, version, package hash and blob name on updates. It retries conflicting writes up to eight total attempts. This prevents duplicate history for simultaneous identical observations. Distinct overlapping observations can still finish out of order.

### Indexes

The first observation initializes the indexes in the account database.

| Keys | Use |
| --- | --- |
| `_id` | Built-in unique installation lookup |
| `collectionName, skillName, filePath` | Unique installation constraint |
| `skillName, deviceLabel` | Find a named skill across devices |
| `deviceLabel, agentName` | List skills on a device or agent |
| `contentHash` | Find installations with the same package |
| `lastModified` descending | List recent changes |

### Configuration and integration

Set `AZURE_STORAGE_CONNECTION_STRING` on Cyborg. The optional `AZURE_BLOB_CONTAINER` defaults to `endpoint-shield-content`. Blob names follow `{accountId}/skills/content/{firstTwoHashCharacters}/{skillContentHash}`. Conditional uploads avoid overwriting an existing body.

After a successful metadata write and validation, V2 includes `skillInstallationId`, `skillVersion` and `skillPackageHash`. The ingestion payload uses `skill_installation_id`, `skill_version` and `skill_package_hash`. Existing threat reporting rules remain unchanged.

### Compatibility and limitations

- The Gateway may skip description-only changes and unchanged bodies after a failed upload. A forced rescan can resend them. There is no background upload retry.
- A complete scan with `referencedFilesComplete=true` can clear all references. An explicitly incomplete scan merges with known references. Older senders that omit both fields retain prior references, so removing the final script can leave stale metadata.
- Only new history entries use the three-field format. This change does not rewrite existing MongoDB documents or backfill missed scans.

## Verification

Run the focused tests with an isolated embedded MongoDB and simulated blob uploads.

```sh
mvn -B -ntp -pl apps/database-abstractor -am \
  -Dtest=SkillVersionServiceTest,SkillValidationEngineTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Djacoco.skip=true test
```

Coverage includes version 0, duplicate scans, edits, rollback, device and account separation, script changes, failed uploads, recovery, concurrent identical edits, V2 cache hits, V3 isolation and ingestion payloads. The tests inspect the stored BSON keys for successful and missing historical blobs.
