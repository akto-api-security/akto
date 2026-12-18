package com.akto.action;

import com.akto.dao.AgentUsersDao;
import com.akto.dao.GuardrailPoliciesDao;
import com.akto.dao.GuardrailPolicyDraftsDao;
import com.akto.dao.RBACDao;
import com.akto.dto.ApiCollection;
import com.akto.dto.EnterpriseLicenseComplianceCatalog;
import com.akto.dao.context.Context;
import com.akto.database_abstractor_authenticator.JwtAuthenticator;
import com.akto.dto.GuardrailPolicies;
import com.akto.dto.RBAC.Role;
import com.akto.dto.User;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.usage.UsageMetricCalculator;
import com.akto.util.Constants;
import com.akto.util.DashboardMode;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.util.enums.GlobalEnums.GuardrailSource;
import com.akto.util.http_util.CoreHTTPClient;
import com.akto.utils.ArgusCollectionScope;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import com.mongodb.client.result.UpdateResult;

import lombok.Getter;
import lombok.Setter;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.commons.lang3.StringUtils;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;


public class GuardrailPoliciesAction extends UserAction {
    private static final LoggerMaker loggerMaker = new LoggerMaker(GuardrailPoliciesAction.class, LogDb.DASHBOARD);
    private static final ObjectMapper objectMapper = new ObjectMapper();
    private static final OkHttpClient httpClient = CoreHTTPClient.client.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build();


    @Getter
    @Setter
    GuardrailPolicies policy;
    // For updating existing policies / returning a saved draft id
    @Getter
    @Setter
    private String hexId;

    // When publishing a new policy from a draft, delete this draft after a successful create.
    @Setter
    private String draftHexId;

    // For approving a server to bypass an "approval" behaviour (from threat activity).
    @Setter
    private String approvedServerId;   // the request Host that triggered the violation
    @Setter
    private String approvedServerName; // display name (optional)
    @Setter
    private String approvalMode;       // ALWAYS | DURATION | COUNT
    @Setter
    private int approvalValue;         // DURATION: number of days; COUNT: number of times
    // Target policy: either hexId (preferred) or policyName (the threat event's filterId).
    @Setter
    private String policyName;

    @Getter
    private List<GuardrailPolicies> guardrailPolicies;

    @Getter
    private List<GuardrailPolicies> guardrailPolicyDrafts;

    @Getter
    private long total;

    /** Total drafts matching the context filter before the 200-row cap. */
    @Getter
    private long draftsTotal;

    @Getter
    private boolean draftsTruncated;

    @Setter
    private List<String> policyIds;

    @Setter
    private int skip;
    @Setter
    private int limit;

    // For playground testing
    @Setter
    private String testInput;
    @Getter
    private BasicDBObject playgroundResult;


    private static final int DEFAULT_FETCH_LIMIT = 20;
    private static final int MAX_FETCH_LIMIT = 100;

    // Some accounts have no <accountId>-guardrails.akto.io machine; for those, fall back to a
    // nginx guardrails machine.
    private static final int FALLBACK_GUARDRAIL_ACCOUNT_ID = 1726615470;
    private static final String FALLBACK_GUARDRAIL_SERVICE_URL = "https://" + FALLBACK_GUARDRAIL_ACCOUNT_ID + "-guardrails.akto.io";

    public String fetchGuardrailPolicies() {
        try {
            // Mongo treats limit <= 0 as "unlimited", so clamp instead of passing it through as-is.
            skip = Math.max(skip, 0);
            limit = limit <= 0 ? DEFAULT_FETCH_LIMIT : Math.min(limit, MAX_FETCH_LIMIT);
            List<ApiCollection> ownCollections = ArgusCollectionScope.getRestrictedCollections(getSUser());
            if (ownCollections == null) {
                this.guardrailPolicies = GuardrailPoliciesDao.instance.findAllSortedByCreatedTimestamp(skip, limit);
                this.total = GuardrailPoliciesDao.instance.getTotalCount();
            } else {
                // Users limited to collections don't see policies that target only other teams' servers
                Set<String> allowedTargets = allowedTargets(ownCollections);
                List<GuardrailPolicies> visible = new ArrayList<>();
                for (GuardrailPolicies p : GuardrailPoliciesDao.instance.findAllSortedByCreatedTimestamp(0, 0)) {
                    if (isVisibleToScope(p, allowedTargets)) visible.add(p);
                }
                this.total = visible.size();
                this.guardrailPolicies = new ArrayList<>(visible.subList(Math.min(skip, visible.size()), Math.min(skip + limit, visible.size())));
            }

            // Resolve targetTags/targetDeviceIds → device IDs fresh on every fetch.
            // applyToDeviceIds left null (never set below) = no targeting configured → apply to all devices.
            // applyToDeviceIds set to a List (possibly empty, when targeting matches zero devices)
            // = targeting configured → apply only to the listed device labels; empty means apply to none.
            // null vs. an empty List must stay distinguishable on the wire — do not collapse them.
            for (GuardrailPolicies p : this.guardrailPolicies) {
                boolean hasTagTargeting = p.getTargetTags() != null && !p.getTargetTags().isEmpty();
                boolean hasTargeting = hasTagTargeting
                        || (p.getTargetDeviceIds() != null && !p.getTargetDeviceIds().isEmpty());
                if (hasTargeting) {
                    p.setApplyToDeviceIds(AgentUsersDao.instance.findDeviceIdsByTags(
                            p.getTargetTags(), p.getNegatedTargetTags(), p.getTargetDeviceIds(), p.isNegatedTargetDeviceIds()));
                }
                EnterpriseLicenseComplianceCatalog.applyToPolicy(p);
            }

            loggerMaker.info("Fetched " + guardrailPolicies.size() + " guardrail policies out of " + total + " total");

            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching guardrail policies: " + e.getMessage(), LogDb.DASHBOARD);
            return ERROR.toUpperCase();
        }
    }


    private static final int MAX_IGNORE_PHRASES = 50;
    private static final int MIN_IGNORE_PHRASE_LENGTH = 3;
    private static final int MAX_IGNORE_PHRASE_LENGTH = 200;
    private static final Pattern HTTP_HEADER_NAME = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");

    private String validateIgnorePhrases(List<GuardrailPolicies.IgnorePhrase> ignorePhrases) {
        if (ignorePhrases == null) {
            return null;
        }
        if (ignorePhrases.size() > MAX_IGNORE_PHRASES) {
            return "Too many ignore phrases: max " + MAX_IGNORE_PHRASES + " allowed per policy";
        }
        for (GuardrailPolicies.IgnorePhrase ignorePhrase : ignorePhrases) {
            String phrase = ignorePhrase.getPhrase();
            if (StringUtils.isBlank(phrase)) {
                return "Ignore phrase cannot be blank";
            }
            if (phrase.length() < MIN_IGNORE_PHRASE_LENGTH || phrase.length() > MAX_IGNORE_PHRASE_LENGTH) {
                return "Ignore phrase length must be between " + MIN_IGNORE_PHRASE_LENGTH
                        + " and " + MAX_IGNORE_PHRASE_LENGTH + " characters: " + phrase;
            }
            if (ignorePhrase.getIsRegex()) {
                try {
                    java.util.regex.Pattern.compile(phrase);
                } catch (java.util.regex.PatternSyntaxException e) {
                    return "Invalid regex in ignore phrase: " + phrase;
                }
            }
        }
        return null;
    }

    private static String validateAndNormalizeBlockedMessages(GuardrailPolicies policy) {
        GuardrailPolicies.BlockedMessageByHeader config = policy.getBlockedMessageByHeader();
        if (config == null) return null;
        List<GuardrailPolicies.BlockedMessageOverride> overrides = config.getOverrides();
        if (overrides == null) return "Provide a list of header-based blocked messages.";
        if (overrides.isEmpty()) return null;
        if (StringUtils.isBlank(policy.getBlockedMessage())) return "Enter a default blocked message.";

        String headerName = StringUtils.trimToEmpty(config.getHeaderName());
        if (!HTTP_HEADER_NAME.matcher(headerName).matches()) return "Enter a valid request header name.";
        config.setHeaderName(headerName);

        Set<String> values = new HashSet<>();
        for (GuardrailPolicies.BlockedMessageOverride override : overrides) {
            String headerValue = override == null ? null : override.getHeaderValue();
            if (StringUtils.isBlank(headerValue) || headerValue.indexOf('\r') >= 0 || headerValue.indexOf('\n') >= 0) {
                return "Enter a header value on one line for each blocked message.";
            }
            if (StringUtils.isBlank(override.getMessage())) return "Enter a blocked message for each header value.";
            String normalizedValue = headerValue.trim();
            if (!values.add(normalizedValue)) return "Each header value can have only one blocked message.";
            override.setHeaderValue(normalizedValue);
        }
        return null;
    }

    public String createGuardrailPolicy() {
        try {
            User user = getSUser();
            int currentTime = Context.now();

            String ignorePhrasesError = validateIgnorePhrases(policy.getIgnorePhrases());
            if (ignorePhrasesError != null) {
                loggerMaker.errorAndAddToDb("Invalid ignore phrases: " + ignorePhrasesError, LogDb.DASHBOARD);
                addActionError(ignorePhrasesError);
                return ERROR.toUpperCase();
            }

            String blockedMessageError = validateAndNormalizeBlockedMessages(policy);
            if (blockedMessageError != null) {
                addActionError(blockedMessageError);
                return ERROR.toUpperCase();
            }

            boolean isGithubWorkflow = policy.getSource() == GuardrailSource.GITHUB_WORKFLOW
                    && StringUtils.isNotBlank(policy.getSourceHash());

            CONTEXT_SOURCE contextSource = Context.contextSource.get();
            if (contextSource == null) {
                contextSource = CONTEXT_SOURCE.AGENTIC;
            }
            String createdByValue = user.getLogin();

            if (isGithubWorkflow) {
                GuardrailPolicies existing = GuardrailPoliciesDao.instance.findOne(
                    Filters.and(
                        Filters.eq("name", policy.getName()),
                        Filters.eq("contextSource", contextSource)
                    )
                );
                if (existing != null && policy.getSourceHash().equals(existing.getSourceHash())) {
                    loggerMaker.infoAndAddToDb("GITHUB_WORKFLOW: sourceHash unchanged, skipping update for: " + policy.getName());
                    return SUCCESS.toUpperCase();
                }
                if (existing != null) {
                    hexId = existing.getId().toHexString();
                    loggerMaker.infoAndAddToDb("GITHUB_WORKFLOW: sourceHash changed, updating policy: " + policy.getName());
                } else {
                    hexId = null;
                    loggerMaker.infoAndAddToDb("GITHUB_WORKFLOW: no existing policy, inserting: " + policy.getName());
                }
                createdByValue = GuardrailSource.GITHUB_WORKFLOW.getDisplayName();
            }

            loggerMaker.info("createGuardrailPolicy called with hexId: " + hexId);
            loggerMaker.info("Policy object received: " + (policy != null ? policy.getName() : "null"));
            loggerMaker.info("Context source for guardrail: " + contextSource);

            // Ensure policy object has required timestamps and user info
            if (hexId != null && !hexId.isEmpty()) {
                // Update existing - keep original createdTimestamp, update updatedTimestamp and updatedBy
                if (policy.getUpdatedTimestamp() == 0) {
                    policy.setUpdatedTimestamp(currentTime);
                }
                policy.setUpdatedBy(user.getLogin()); // Always update who modified it
            } else {
                // Create new - only set creation fields, not update fields
                if (policy.getCreatedTimestamp() == 0) {
                    policy.setCreatedTimestamp(currentTime);
                }
                if (policy.getCreatedBy() == null || policy.getCreatedBy().isEmpty()) {
                    policy.setCreatedBy(user.getLogin());
                }
                // Don't set updatedTimestamp and updatedBy for new records
            }

            // Parse and authorize the draft before any policy write. A bad id must not
            // leave a saved policy with a 422, and a scoped user must not delete another team's draft.
            ObjectId draftObjId = null;
            if (StringUtils.isNotBlank(draftHexId)) {
                try {
                    draftObjId = new ObjectId(draftHexId);
                } catch (IllegalArgumentException e) {
                    addActionError("Invalid draft id");
                    return ERROR.toUpperCase();
                }
                GuardrailPolicies draft = GuardrailPolicyDraftsDao.instance.findOne(
                    Filters.and(
                        Filters.eq(Constants.ID, draftObjId),
                        GuardrailPoliciesDao.contextSourceFilter()
                    )
                );
                if (draft != null) {
                    String draftAccessError = validateDraftManageAccess(draft);
                    if (draftAccessError != null) {
                        addActionError(draftAccessError);
                        return ERROR.toUpperCase();
                    }
                }
            }

            boolean isCreate = (hexId == null || hexId.isEmpty());

            // Use upsert operation
            Bson filter = !isCreate
                ? Filters.eq(Constants.ID, new ObjectId(hexId))
                : Filters.eq("name", policy.getName()); // or use another unique identifier

            // The saved policy and the one it replaces (if any) must both be within the user's scope
            String accessError = validatePolicyAccess(() -> {
                List<GuardrailPolicies> policiesToCheck = new ArrayList<>();
                policiesToCheck.add(policy);
                GuardrailPolicies existingPolicy = GuardrailPoliciesDao.instance.findOne(filter);
                if (existingPolicy != null) {
                    policiesToCheck.add(existingPolicy);
                }
                return policiesToCheck;
            });
            if (accessError != null) {
                addActionError(accessError);
                return ERROR.toUpperCase();
            }
            
            EnterpriseLicenseComplianceCatalog.applyToPolicy(policy);

            // userMetadata is derived solely from policy.targetUserNames — the explicit "Users"
            // picks — never combined with the identities behind targetDeviceIds (device targeting
            // stays purely device-level, resolved separately via applyToDeviceIds). targetUserNames
            // itself is never persisted (see GuardrailPolicies#targetUserNames, @BsonIgnore);
            // userMetadata is the durable record of which identities were picked, so it's always
            // re-resolved fresh from live sources here rather than trusting whatever the client sent.
            policy.setUserMetadata(AgentUsersDao.instance.resolveUserMetadata(policy.getTargetUserNames()));

            List<Bson> updates = buildPolicyUpdates(policy, contextSource);

            // Only set createdBy and createdTimestamp on insert
            updates.add(Updates.setOnInsert("createdBy", createdByValue));
            updates.add(Updates.setOnInsert("createdTimestamp", currentTime));
            updates.add(Updates.set("updatedTimestamp", currentTime));

            // Only set updatedTimestamp and updatedBy on actual updates (when hexId exists)
            if (!isCreate) {
                String updatedByValue = user.getLogin();
                if (isGithubWorkflow) {
                    updatedByValue = GuardrailSource.GITHUB_WORKFLOW.getDisplayName();
                }
                updates.add(Updates.set("updatedBy", updatedByValue));
            }

            // Perform upsert using updateOne with upsert option
            UpdateResult createResult = GuardrailPoliciesDao.instance.getMCollection().updateOne(
                filter,
                Updates.combine(updates),
                new UpdateOptions().upsert(true)
            );

            if (isCreate && createResult.getUpsertedId() != null) {
                hexId = createResult.getUpsertedId().asObjectId().getValue().toHexString();
            }

            // Best-effort draft cleanup — a delete failure must not fail a successful publish.
            if (draftObjId != null) {
                try {
                    GuardrailPolicyDraftsDao.instance.getMCollection().deleteOne(
                        Filters.and(
                            Filters.eq(Constants.ID, draftObjId),
                            GuardrailPoliciesDao.contextSourceFilter()
                        )
                    );
                } catch (Exception deleteEx) {
                    loggerMaker.errorAndAddToDb(
                        "Failed to delete draft " + draftHexId + " after publishing policy: " + deleteEx.getMessage(),
                        LogDb.DASHBOARD
                    );
                }
            }

            String action = isCreate ? "Created" : "Updated";
            loggerMaker.info(action + " guardrail policy: " + policy.getName() + " by user: " + user.getLogin());

            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error creating guardrail policy: " + e.getMessage(), LogDb.DASHBOARD);
            return ERROR.toUpperCase();
        }
    }

    public String saveGuardrailPolicyDraft() {
        try {
            if (policy == null) {
                addActionError("Draft policy payload is required");
                return ERROR.toUpperCase();
            }

            User user = getSUser();
            int currentTime = Context.now();

            CONTEXT_SOURCE contextSource = Context.contextSource.get();
            if (contextSource == null) {
                contextSource = CONTEXT_SOURCE.AGENTIC;
            }

            // Drafts are never enforced; always persist as inactive.
            policy.setActive(false);
            policy.setContextSource(contextSource);

            boolean isUpdate = StringUtils.isNotBlank(hexId);
            ObjectId draftId;
            try {
                draftId = isUpdate ? new ObjectId(hexId) : new ObjectId();
            } catch (IllegalArgumentException e) {
                addActionError("Invalid draft id");
                return ERROR.toUpperCase();
            }
            if (!isUpdate) {
                hexId = draftId.toHexString();
            }

            Bson filter = Filters.eq(Constants.ID, draftId);

            // Role only on insert. On update, also check the stored draft is visible to this user.
            // Do not run the publish-time "must pick servers" rule — unfinished drafts usually
            // still have applyToAllServers or an empty target list.
            String roleError = validateManageRole();
            if (roleError != null) {
                addActionError(roleError);
                return ERROR.toUpperCase();
            }
            if (isUpdate) {
                GuardrailPolicies existing = GuardrailPolicyDraftsDao.instance.findOne(filter);
                if (existing == null) {
                    addActionError("Draft not found");
                    return ERROR.toUpperCase();
                }
                String draftAccessError = validateDraftManageAccess(existing);
                if (draftAccessError != null) {
                    addActionError(draftAccessError);
                    return ERROR.toUpperCase();
                }
                if (StringUtils.isBlank(policy.getCreatedBy())) {
                    policy.setCreatedBy(existing.getCreatedBy());
                }
                if (policy.getCreatedTimestamp() == 0) {
                    policy.setCreatedTimestamp(existing.getCreatedTimestamp());
                }
                if (policy.getRogueAgentDetectionPrompt() == null) {
                    // An older draft client can omit the field while a newer client is editing it.
                    filter = Filters.and(filter,
                        Filters.eq("rogueAgentDetectionPrompt", existing.getRogueAgentDetectionPrompt()));
                    policy.setRogueAgentDetectionPrompt(existing.getRogueAgentDetectionPrompt());
                }
                policy.setUpdatedTimestamp(currentTime);
                policy.setUpdatedBy(user.getLogin());
            } else {
                if (policy.getCreatedTimestamp() == 0) {
                    policy.setCreatedTimestamp(currentTime);
                }
                if (StringUtils.isBlank(policy.getCreatedBy())) {
                    policy.setCreatedBy(user.getLogin());
                }
                policy.setUpdatedTimestamp(currentTime);
            }

            EnterpriseLicenseComplianceCatalog.applyToPolicy(policy);
            policy.setUserMetadata(AgentUsersDao.instance.resolveUserMetadata(policy.getTargetUserNames()));

            policy.setId(draftId);
            policy.setExpireAt(GuardrailPolicyDraftsDao.expireAtFromNow());

            // Full-document replace so toggling a detector off (or clearing description) actually
            // removes the field. buildPolicyUpdates would leave the previous value in place.
            if (isUpdate) {
                UpdateResult replaceResult = GuardrailPolicyDraftsDao.instance.getMCollection().replaceOne(
                    filter,
                    policy,
                    new ReplaceOptions().upsert(false)
                );
                if (replaceResult.getMatchedCount() == 0) {
                    addActionError("Draft was changed or removed. Reload it before saving.");
                    return ERROR.toUpperCase();
                }
            } else {
                GuardrailPolicyDraftsDao.instance.getMCollection().insertOne(policy);
            }

            loggerMaker.info("Saved guardrail policy draft: " + hexId + " by user: " + user.getLogin());
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error saving guardrail policy draft: " + e.getMessage(), LogDb.DASHBOARD);
            return ERROR.toUpperCase();
        }
    }

    public String fetchGuardrailPolicyDrafts() {
        try {
            List<ApiCollection> ownCollections = ArgusCollectionScope.getRestrictedCollections(getSUser());
            this.draftsTotal = GuardrailPolicyDraftsDao.instance.countMatchingContext();
            List<GuardrailPolicies> drafts = GuardrailPolicyDraftsDao.instance.findAllSortedByUpdatedTimestamp();
            if (ownCollections != null) {
                Set<String> allowedTargets = allowedTargets(ownCollections);
                List<GuardrailPolicies> visible = new ArrayList<>();
                for (GuardrailPolicies p : drafts) {
                    if (isVisibleToScope(p, allowedTargets)) visible.add(p);
                }
                drafts = visible;
                // Cap applies before scope filter; report truncation from the unscoped fetch size.
                this.draftsTruncated = this.draftsTotal > GuardrailPolicyDraftsDao.MAX_FETCH;
            } else {
                this.draftsTruncated = this.draftsTotal > drafts.size();
            }
            this.guardrailPolicyDrafts = drafts;
            loggerMaker.info("Fetched " + drafts.size() + " guardrail policy drafts"
                + (draftsTruncated ? " (truncated, total=" + draftsTotal + ")" : ""));
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching guardrail policy drafts: " + e.getMessage(), LogDb.DASHBOARD);
            return ERROR.toUpperCase();
        }
    }

    private List<Bson> buildPolicyUpdates(GuardrailPolicies p, CONTEXT_SOURCE contextSource) {
        List<Bson> updates = new ArrayList<>();

        updates.add(Updates.set("name", p.getName()));
        updates.add(Updates.set("contextSource", contextSource));
        updates.add(Updates.set("applyOnResponse", p.isApplyOnResponse()));
        updates.add(Updates.set("applyOnRequest", p.isApplyOnRequest()));
        updates.add(Updates.set("applyToAllServers", p.isApplyToAllServers()));
        updates.add(Updates.set("active", p.isActive()));
        updates.add(Updates.set("negatedAgentServers", p.isNegatedAgentServers()));
        updates.add(Updates.set("negatedMcpServers", p.isNegatedMcpServers()));
        updates.add(Updates.set("negatedLlmServers", p.isNegatedLlmServers()));

        if (StringUtils.isNotBlank(p.getDescription())) {
            updates.add(Updates.set("description", p.getDescription()));
        }
        if (StringUtils.isNotBlank(p.getBlockedMessage())) {
            updates.add(Updates.set("blockedMessage", p.getBlockedMessage()));
        }
        GuardrailPolicies.BlockedMessageByHeader blockedMessageByHeader = p.getBlockedMessageByHeader();
        if (blockedMessageByHeader != null) {
            if (blockedMessageByHeader.getOverrides().isEmpty()) {
                updates.add(Updates.unset("blockedMessageByHeader"));
            } else {
                updates.add(Updates.set("blockedMessageByHeader", blockedMessageByHeader));
            }
        }
        if (StringUtils.isNotBlank(p.getSeverity())) {
            updates.add(Updates.set("severity", p.getSeverity()));
        }
        if (StringUtils.isNotBlank(p.getSelectedCollection())) {
            updates.add(Updates.set("selectedCollection", p.getSelectedCollection()));
        }
        if (StringUtils.isNotBlank(p.getSelectedModel())) {
            updates.add(Updates.set("selectedModel", p.getSelectedModel()));
        }
        if (p.getDeniedTopics() != null) {
            updates.add(Updates.set("deniedTopics", p.getDeniedTopics()));
        }
        if (p.getPiiTypes() != null) {
            updates.add(Updates.set("piiTypes", p.getPiiTypes()));
        }
        if (p.getRegexPatterns() != null) {
            updates.add(Updates.set("regexPatterns", p.getRegexPatterns()));
        }
        if (p.getRegexPatternsV2() != null) {
            updates.add(Updates.set("regexPatternsV2", p.getRegexPatternsV2()));
        }
        if (p.getContentFiltering() != null) {
            updates.add(Updates.set("contentFiltering", p.getContentFiltering()));
        }
        if (p.getLlmRule() != null) {
            updates.add(Updates.set("llmRule", p.getLlmRule()));
        }
        if (p.getRedactionRules() != null) {
            updates.add(Updates.set("redactionRules", p.getRedactionRules()));
        }
        if (p.getBasePromptRule() != null) {
            updates.add(Updates.set("basePromptRule", p.getBasePromptRule()));
        }
        if (p.getGibberishDetection() != null) {
            updates.add(Updates.set("gibberishDetection", p.getGibberishDetection()));
        }
        if (p.getAnonymizeDetection() != null) {
            updates.add(Updates.set("anonymizeDetection", p.getAnonymizeDetection()));
        }
        if (p.getBanCodeDetection() != null) {
            updates.add(Updates.set("banCodeDetection", p.getBanCodeDetection()));
        }
        if (p.getSecretsDetection() != null) {
            updates.add(Updates.set("secretsDetection", p.getSecretsDetection()));
        }
        if (p.getSentimentDetection() != null) {
            updates.add(Updates.set("sentimentDetection", p.getSentimentDetection()));
        }
        if (p.getTokenLimitDetection() != null) {
            updates.add(Updates.set("tokenLimitDetection", p.getTokenLimitDetection()));
        }
        if (p.getAnomalyDetection() != null) {
            updates.add(Updates.set("anomalyDetection", p.getAnomalyDetection()));
        }
        if (p.getRogueAgentDetectionEnabled() != null) {
            updates.add(Updates.set("rogueAgentDetectionEnabled", p.getRogueAgentDetectionEnabled()));
        }
        if (p.getRogueAgentDetectionPrompt() != null) {
            updates.add(Updates.set("rogueAgentDetectionPrompt", p.getRogueAgentDetectionPrompt()));
        }
        if (p.getSelectedMcpServers() != null) {
            updates.add(Updates.set("selectedMcpServers", p.getSelectedMcpServers()));
        }
        if (p.getSelectedAgentServers() != null) {
            updates.add(Updates.set("selectedAgentServers", p.getSelectedAgentServers()));
        }
        if (p.getSelectedMcpServersV2() != null) {
            updates.add(Updates.set("selectedMcpServersV2", p.getSelectedMcpServersV2()));
        }
        if (p.getSelectedAgentServersV2() != null) {
            updates.add(Updates.set("selectedAgentServersV2", p.getSelectedAgentServersV2()));
        }
        if (p.getSelectedLlmServersV2() != null) {
            updates.add(Updates.set("selectedLlmServersV2", p.getSelectedLlmServersV2()));
        }
        if (p.getBlockedHosts() != null) {
            updates.add(Updates.set("blockedHosts", p.getBlockedHosts()));
        }
        if (p.getIgnorePhrases() != null) {
            updates.add(Updates.set("ignorePhrases", p.getIgnorePhrases()));
        }
        if (p.getTargetDeviceIds() != null) {
            updates.add(Updates.set("targetDeviceIds", p.getTargetDeviceIds()));
        }
        // targetUserNames is intentionally never persisted (@BsonIgnore) — it's an inbound-only
        // request field; userMetadata (set unconditionally below) is the durable record instead.
        if (p.getTargetTags() != null) {
            updates.add(Updates.set("targetTags", p.getTargetTags()));
        }
        // Always set (not conditional) so toggling back to false (Include) actually persists.
        updates.add(Updates.set("negatedTargetTags", p.getNegatedTargetTags()));
        updates.add(Updates.set("negatedTargetDeviceIds", p.isNegatedTargetDeviceIds()));
        updates.add(Updates.set("negatedTargetUserNames", p.isNegatedTargetUserNames()));
        // Always set (never conditional): computed fresh from targetDeviceIds/targetUserNames
        // right before this call, so it must overwrite any stale snapshot from a previous save.
        updates.add(Updates.set("userMetadata", p.getUserMetadata()));
        updates.add(Updates.set("blockPersonalAccounts", p.isBlockPersonalAccounts()));
        updates.add(Updates.set("blockPublicShare", p.isBlockPublicShare()));
        updates.add(Updates.set("blockedHostsAllowOnly", p.isBlockedHostsAllowOnly()));
        updates.add(Updates.set("skipEnterpriseAccounts", p.isSkipEnterpriseAccounts()));
        if (StringUtils.isNotBlank(p.getBehaviour())) {
            updates.add(Updates.set("behaviour", p.getBehaviour()));
        }
        if (p.getApprovedServers() != null) {
            updates.add(Updates.set("approvedServers", p.getApprovedServers()));
        }
        if (StringUtils.isNotBlank(p.getUrl())) {
            updates.add(Updates.set("url", p.getUrl()));
        }
        if (p.getConfidenceScore() > 0) {
            updates.add(Updates.set("confidenceScore", p.getConfidenceScore()));
        }
        if (p.getSource() != null) {
            updates.add(Updates.set("source", p.getSource()));
        }
        if (StringUtils.isNotBlank(p.getSourceHash())) {
            updates.add(Updates.set("sourceHash", p.getSourceHash()));
        }
        if (p.getEnterpriseLicenseComplianceCategories() != null) {
            updates.add(Updates.set("enterpriseLicenseComplianceCategories", p.getEnterpriseLicenseComplianceCategories()));
        }

        return updates;
    }

    public String deleteGuardrailPolicies() {
        try {
            if (policyIds == null || policyIds.isEmpty()) {
                loggerMaker.errorAndAddToDb("No policy IDs provided for deletion", LogDb.DASHBOARD);
                return ERROR.toUpperCase();
            }

            User user = getSUser();
            List<ObjectId> objectIds = new ArrayList<>();
            for (String id : policyIds) {
                objectIds.add(new ObjectId(id));
            }

            Bson filter = Filters.in(GuardrailPoliciesDao.ID, objectIds);
            String accessError = validatePolicyAccess(() -> {
                List<GuardrailPolicies> toCheck = new ArrayList<>();
                toCheck.addAll(GuardrailPoliciesDao.instance.findAll(filter));
                toCheck.addAll(GuardrailPolicyDraftsDao.instance.findAll(filter));
                return toCheck;
            });
            if (accessError != null) {
                addActionError(accessError);
                return ERROR.toUpperCase();
            }
            GuardrailPoliciesDao.instance.getMCollection().deleteMany(filter);
            // Same ids may belong to drafts; ObjectIds are unique across collections.
            GuardrailPolicyDraftsDao.instance.getMCollection().deleteMany(filter);

            loggerMaker.info("Deleted " + policyIds.size() + " guardrail policies/drafts by user: " + user.getLogin());

            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error deleting guardrail policies: " + e.getMessage(), LogDb.DASHBOARD);
            return ERROR.toUpperCase();
        }
    }

    /*
     * Argus only (other products and accounts without the RBAC feature are not affected):
     * - only Admin and Threat Engineer base roles (including custom roles on them) can create, edit,
     *   delete or approve guardrail policies
     * - users limited to specific collections can manage only policies that target their own
     *   collections: no "apply to all", no exclude mode, and every selected server must be theirs
     * The policies are only loaded when the user is limited. Returns an error message, or null if allowed.
     */
    /** Admin / Threat Engineer role check only. Shared by publish and draft paths. */
    private String validateManageRole() {
        Integer accountId = Context.accountId.get();
        // Same as roleAccessInterceptor: roles are only enforced on metered (SaaS / on-prem) dashboards with the RBAC feature
        if (accountId == null || getSUser() == null || !ArgusCollectionScope.isArgusContext() || !DashboardMode.isMetered()
                || !UsageMetricCalculator.isRbacFeatureAvailable(accountId)) {
            return null;
        }
        Role role = RBACDao.getCurrentRoleForUser(getSUser().getId(), accountId);
        if (role != Role.ADMIN && role != Role.THREAT_ENGINEER) {
            return "Only Admin and Threat Engineer roles can manage guardrail policies";
        }
        return null;
    }

    /**
     * Role check plus visibility for a stored draft. Does not require selected servers —
     * unfinished drafts usually still have applyToAllServers or an empty target list.
     */
    private String validateDraftManageAccess(GuardrailPolicies draft) {
        String roleError = validateManageRole();
        if (roleError != null) {
            return roleError;
        }
        List<ApiCollection> ownCollections = ArgusCollectionScope.getRestrictedCollections(getSUser());
        if (ownCollections == null) {
            return null;
        }
        Set<String> allowedTargets = allowedTargets(ownCollections);
        if (!isVisibleToScope(draft, allowedTargets)) {
            return "You can apply guardrail policies only to the collections assigned to you";
        }
        return null;
    }

    private String validatePolicyAccess(Supplier<List<GuardrailPolicies>> policies) {
        String roleError = validateManageRole();
        if (roleError != null) {
            return roleError;
        }

        List<ApiCollection> ownCollections = ArgusCollectionScope.getRestrictedCollections(getSUser());
        if (ownCollections == null) {
            return null;
        }
        Set<String> allowedTargets = allowedTargets(ownCollections);

        String scopeError = "You can apply guardrail policies only to the collections assigned to you";
        for (GuardrailPolicies p : policies.get()) {
            if (p.isApplyToAllServers() || p.isNegatedAgentServers() || p.isNegatedMcpServers() || p.isNegatedLlmServers()) {
                return scopeError;
            }
            List<String> targets = policyTargets(p);
            if (targets.isEmpty()) {
                return scopeError;
            }
            for (String target : targets) {
                if (target == null || !allowedTargets.contains(target)) {
                    return scopeError;
                }
            }
        }
        return null;
    }

    static Set<String> allowedTargets(List<ApiCollection> ownCollections) {
        Set<String> allowedTargets = new HashSet<>();
        for (ApiCollection collection : ownCollections) {
            allowedTargets.add(String.valueOf(collection.getId()));
            if (collection.getHostName() != null) allowedTargets.add(collection.getHostName());
            if (collection.getName() != null) allowedTargets.add(collection.getName());
            if (collection.getDisplayName() != null) allowedTargets.add(collection.getDisplayName());
        }
        return allowedTargets;
    }

    static List<String> policyTargets(GuardrailPolicies p) {
        List<String> targets = new ArrayList<>();
        if (p.getSelectedMcpServers() != null) targets.addAll(p.getSelectedMcpServers());
        if (p.getSelectedAgentServers() != null) targets.addAll(p.getSelectedAgentServers());
        for (List<GuardrailPolicies.SelectedServer> servers : Arrays.asList(
                p.getSelectedMcpServersV2(), p.getSelectedAgentServersV2(), p.getSelectedLlmServersV2())) {
            if (servers == null) continue;
            for (GuardrailPolicies.SelectedServer server : servers) {
                targets.add(server.getId() != null ? server.getId() : server.getName());
            }
        }
        return targets;
    }

    /** Global policies (apply to all, exclude mode, no servers picked) also cover the user's servers, so they stay visible. */
    static boolean isVisibleToScope(GuardrailPolicies p, Set<String> allowedTargets) {
        if (p.isApplyToAllServers() || p.isNegatedAgentServers() || p.isNegatedMcpServers() || p.isNegatedLlmServers()) {
            return true;
        }
        List<String> targets = policyTargets(p);
        return targets.isEmpty() || targets.stream().anyMatch(allowedTargets::contains);
    }

    private static final int MAX_APPROVAL_DAYS = 365;
    private static final int MAX_APPROVAL_COUNT = 100000;

    /**
     * Approve a single server to bypass this policy's "approval" behaviour.
     * Called from the threat-activity "Approve" action. Upserts one entry into the policy's
     * approvedServers list keyed by serverId (the request Host): updates it in place if the
     * server is already approved, otherwise appends a new entry.
     */
    public String approveServerForPolicy() {
        try {
            if (StringUtils.isBlank(approvedServerId)) {
                addActionError("Server id is required");
                return ERROR.toUpperCase();
            }

            // Resolve the target policy by hexId (preferred) or by name (the threat event's filterId).
            ObjectId policyObjId;
            if (StringUtils.isNotBlank(hexId)) {
                policyObjId = new ObjectId(hexId);
            } else if (StringUtils.isNotBlank(policyName)) {
                GuardrailPolicies existing = GuardrailPoliciesDao.instance.findOne(Filters.eq("name", policyName));
                if (existing == null || existing.getId() == null) {
                    addActionError("No guardrail policy found with name: " + policyName);
                    return ERROR.toUpperCase();
                }
                policyObjId = existing.getId();
            } else {
                addActionError("Policy id or policy name is required");
                return ERROR.toUpperCase();
            }

            String accessError = validatePolicyAccess(() -> GuardrailPoliciesDao.instance.findAll(Filters.eq(Constants.ID, policyObjId)));
            if (accessError != null) {
                addActionError(accessError);
                return ERROR.toUpperCase();
            }

            GuardrailPolicies.ApprovalMode mode;
            try {
                mode = GuardrailPolicies.ApprovalMode.valueOf(
                        StringUtils.upperCase(StringUtils.trimToEmpty(approvalMode)));
            } catch (IllegalArgumentException e) {
                addActionError("Invalid approval mode: " + approvalMode);
                return ERROR.toUpperCase();
            }

            int now = Context.now();
            long expiredAt = 0;
            int expiredAfter = 0;
            switch (mode) {
                case DURATION:
                    if (approvalValue <= 0 || approvalValue > MAX_APPROVAL_DAYS) {
                        addActionError("Number of days must be between 1 and " + MAX_APPROVAL_DAYS);
                        return ERROR.toUpperCase();
                    }
                    expiredAt = now + (long) approvalValue * 86400L;
                    break;
                case COUNT:
                    if (approvalValue <= 0 || approvalValue > MAX_APPROVAL_COUNT) {
                        addActionError("Number of times must be between 1 and " + MAX_APPROVAL_COUNT);
                        return ERROR.toUpperCase();
                    }
                    expiredAfter = approvalValue;
                    break;
                case ALWAYS:
                default:
                    break;
            }

            String login = getSUser().getLogin();

            // Persist mode as its String name — the Mongo driver has no codec for the bare
            // ApprovalMode enum, and the guardrails-service reads it as a string anyway.
            String modeName = mode.name();

            // 1) Update the entry in place if this server is already approved (positional operator).
            UpdateResult res = GuardrailPoliciesDao.instance.getMCollection().updateOne(
                Filters.and(
                    Filters.eq(Constants.ID, policyObjId),
                    Filters.eq("approvedServers.serverId", approvedServerId)
                ),
                Updates.combine(
                    Updates.set("approvedServers.$.mode", modeName),
                    Updates.set("approvedServers.$.expiredAfter", expiredAfter),
                    Updates.set("approvedServers.$.expiredAt", expiredAt),
                    Updates.set("approvedServers.$.serverName", approvedServerName),
                    Updates.set("approvedServers.$.approvedAt", (long) now),
                    Updates.set("approvedServers.$.approvedBy", login)
                )
            );

            // 2) Not present yet -> append a new entry. Use a BasicDBObject (always has a codec)
            // rather than the POJO to avoid enum/POJO codec resolution issues.
            if (res.getMatchedCount() == 0) {
                BasicDBObject approvedServerDoc = new BasicDBObject()
                        .append("serverId", approvedServerId)
                        .append("serverName", approvedServerName)
                        .append("mode", modeName)
                        .append("expiredAfter", expiredAfter)
                        .append("expiredAt", expiredAt)
                        .append("approvedAt", (long) now)
                        .append("approvedBy", login);
                GuardrailPoliciesDao.instance.getMCollection().updateOne(
                    Filters.eq(Constants.ID, policyObjId),
                    Updates.push("approvedServers", approvedServerDoc)
                );
            }

            loggerMaker.info("Approved server " + approvedServerId + " (mode=" + mode
                    + ") for policy " + hexId + " by user: " + login);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error approving server for guardrail policy: " + e.getMessage(), LogDb.DASHBOARD);
            return ERROR.toUpperCase();
        }
    }

    public String guardrailPlayground() {
        try {
            if (testInput == null || testInput.trim().isEmpty()) {
                loggerMaker.errorAndAddToDb("Test input is required for playground testing", LogDb.DASHBOARD);
                return ERROR.toUpperCase();
            }

            User user = getSUser();
            int currentTime = Context.now();

            int accountId = Context.accountId.get();
            String guardrailServiceUrl = "https://" + accountId + "-guardrails.akto.io";
            
            if (accountId == 1768175789) {
                guardrailServiceUrl = "https://ingest.akto.io";
            }

            String validateUrl = guardrailServiceUrl + "/api/validate/requestWithPolicy";

            // Prepare request payload - wrap testInput in JSON with "prompt" key
            BasicDBObject promptObject = new BasicDBObject();
            promptObject.put("prompt", testInput);
            String payloadJson = promptObject.toJson();
            
            BasicDBObject requestPayload = new BasicDBObject();
            requestPayload.put("payload", payloadJson);
            
            // Get context source for the request
            CONTEXT_SOURCE contextSource = Context.contextSource.get();
            if (contextSource == null) {
                contextSource = CONTEXT_SOURCE.AGENTIC;
            }
            requestPayload.put("contextSource", contextSource.name());
            
            // For playground testing, skip threat reporting to TBS
            // This allows testing without creating threat events in the dashboard
            requestPayload.put("skipThreat", true);

            // Policy must be provided directly in the request
            if (policy == null) {
                loggerMaker.errorAndAddToDb("No policy provided for playground testing", LogDb.DASHBOARD);
                return ERROR.toUpperCase();
            }
            
            GuardrailPolicies policyToSend = policy;
            loggerMaker.info("Using provided policy for playground testing: " + policy.getName());

            // Ensure policy is active for playground testing
            policyToSend.setActive(true);
            
            // Set context source if not already set
            if (policyToSend.getContextSource() == null) {
                policyToSend.setContextSource(contextSource);
            }
            
            // Ensure applyOnRequest is set (required for request validation)
            if (!policyToSend.isApplyOnRequest() && !policyToSend.isApplyOnResponse()) {
                policyToSend.setApplyOnRequest(true);
            }

            EnterpriseLicenseComplianceCatalog.applyToPolicy(policyToSend);

            // Serialize policy to JSON and add to request
            try {
                BasicDBObject policyObject = serializePolicyToJson(policyToSend, user, currentTime);
                requestPayload.put("policy", policyObject);
                loggerMaker.info("Playground test with policy: " + policyObject.getString("name"));
                
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("Failed to serialize policy for playground request: " + e.getMessage(), LogDb.DASHBOARD);
                loggerMaker.errorAndAddToDb(e.toString(), LogDb.DASHBOARD);
                return ERROR.toUpperCase();
            }

            // Generate short-lived JWT for authenticating with the guardrail service
            String authToken;
            try {
                authToken = generateGuardrailAuthToken(accountId);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("Failed to generate auth token for guardrail service: " + e.getMessage(), LogDb.DASHBOARD);
                return ERROR.toUpperCase();
            }

            // Call guardrail service using shared HTTP client
            MediaType mediaType = MediaType.parse("application/json");
            RequestBody body = RequestBody.create(requestPayload.toJson(), mediaType);

            Response response = null;
            try {
                response = executeGuardrailRequest(validateUrl, body, authToken);
                if (!response.isSuccessful()) {
                    loggerMaker.info("Guardrail service at " + validateUrl + " returned status " + response.code() + ", falling back");
                    response.close();
                    response = null;
                }
            } catch (IOException e) {
                loggerMaker.info("Error calling guardrail service at " + validateUrl + ": " + e.getMessage() + ", falling back");
            }

            // Any failure to reach/get a successful response from the account's own machine
            // (unknown host, connection error, gateway error, etc.) falls back to a shared machine.
            if (response == null) {
                String fallbackUrl = FALLBACK_GUARDRAIL_SERVICE_URL + "/api/validate/requestWithPolicy";
                try {
                    String fallbackAuthToken = generateGuardrailAuthToken(FALLBACK_GUARDRAIL_ACCOUNT_ID);
                    response = executeGuardrailRequest(fallbackUrl, body, fallbackAuthToken);
                } catch (Exception fallbackException) {
                    loggerMaker.errorAndAddToDb("Error calling fallback guardrail service at " + fallbackUrl + ": " + fallbackException.getMessage(), LogDb.DASHBOARD);
                    return ERROR.toUpperCase();
                }
            }

            try {
                ResponseBody responseBodyObj = response.body();
                String responseBody = (responseBodyObj != null) ? responseBodyObj.string() : "";

                if (response.isSuccessful()) {
                    if (responseBody != null && !responseBody.isEmpty()) {
                        try {
                            // Parse the response
                            this.playgroundResult = BasicDBObject.parse(responseBody);
                            loggerMaker.info("Guardrail playground test completed successfully for policy: " + policy.getName());
                            return SUCCESS.toUpperCase();
                        } catch (Exception parseException) {
                            loggerMaker.errorAndAddToDb("Failed to parse guardrail service response: " + parseException.getMessage() + ". Response body: " + responseBody, LogDb.DASHBOARD);
                            return ERROR.toUpperCase();
                        }
                    } else {
                        loggerMaker.errorAndAddToDb("Guardrail service returned empty response body. Status code: " + response.code(), LogDb.DASHBOARD);
                        return ERROR.toUpperCase();
                    }
                } else {
                    String errorMessage = String.format("Guardrail service returned error. Status: %d, Response: %s", response.code(), responseBody);
                    loggerMaker.errorAndAddToDb(errorMessage, LogDb.DASHBOARD);
                    return ERROR.toUpperCase();
                }
            } catch (IOException e) {
                loggerMaker.errorAndAddToDb("IO error reading guardrail service response: " + e.getMessage(), LogDb.DASHBOARD);
                return ERROR.toUpperCase();
            } finally {
                response.close();
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error in guardrail playground test: " + e.getMessage(), LogDb.DASHBOARD);
            return ERROR.toUpperCase();
        }
    }

    private String generateGuardrailAuthToken(int accountId) throws Exception {
        Map<String, Object> claims = new HashMap<>();
        claims.put("accountId", accountId);
        return JwtAuthenticator.createJWT(claims, "Akto", "invite_user", Calendar.MINUTE, 120);
    }

    private Response executeGuardrailRequest(String url, RequestBody body, String authToken) throws IOException {
        Request request = new Request.Builder()
                .url(url)
                .method("POST", body)
                .addHeader("Content-Type", "application/json")
                .addHeader("Authorization", authToken)
                .build();
        return httpClient.newCall(request).execute();
    }

    /**
     * Serializes a GuardrailPolicies object to BasicDBObject for JSON transmission
     * This method handles all policy fields including nested objects
     */
    private BasicDBObject serializePolicyToJson(GuardrailPolicies policy, User user, int currentTime) {
        // Use Jackson to serialize the DTO to a Map (handles all nested objects automatically)
        @SuppressWarnings("unchecked")
        Map<String, Object> policyMap = objectMapper.convertValue(policy, Map.class);
        
        // Remove internal/MongoDB-specific fields that shouldn't be sent to guardrail service
        policyMap.remove("id");
        policyMap.remove("hexId");
        policyMap.remove("createdTimestamp");
        policyMap.remove("updatedTimestamp");
        policyMap.remove("createdBy");
        policyMap.remove("updatedBy");
        
        // Ensure required fields are set
        String policyName = policy.getName();
        if (policyName == null || policyName.isEmpty()) {
            policyName = "PLAYGROUND_TEST_" + user.getLogin() + "_" + currentTime;
        }
        policyMap.put("name", policyName);
        policyMap.put("active", true); // Always active for playground testing
        
        // Serialize CONTEXT_SOURCE enum to string (Jackson handles this automatically, but ensure it's a string)
        if (policy.getContextSource() != null) {
            policyMap.put("contextSource", policy.getContextSource().name());
        }
        
        // Add policy version for future compatibility
        policyMap.put("policyVersion", "1.0");
        
        // Convert Map to BasicDBObject for compatibility with existing code
        return new BasicDBObject(policyMap);
    }

}
