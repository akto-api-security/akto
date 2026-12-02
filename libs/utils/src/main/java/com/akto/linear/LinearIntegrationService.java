package com.akto.linear;

import com.akto.dao.LinearIntegrationDao;
import com.akto.dao.testing.AgentConversationResultDao;
import com.akto.dao.testing.TestingRunDao;
import com.akto.dao.testing_run_findings.TestingRunIssuesDao;
import com.akto.dao.context.Context;
import com.akto.dto.linear_integration.LinearIntegration;
import com.akto.dto.linear_integration.LinearTeamMapping;
import com.akto.dto.linear_integration.LinearTicketSection;
import com.akto.dto.linear_integration.LinearTicketTemplate;
import com.akto.jobs.executors.LinearTicketSyncJobExecutor;
import com.akto.dto.test_editor.Info;
import com.akto.dto.test_run_findings.TestingIssuesId;
import com.akto.dto.test_run_findings.TestingRunIssues;
import com.akto.dto.testing.AgentConversationResult;
import com.akto.dto.testing.GenericAgentConversation;
import com.akto.dto.testing.TestResult;
import com.akto.dto.testing.TestingRun;
import com.akto.dto.testing.TestingRunResult;
import com.akto.linear.LinearApiClient.LinearIssue;
import com.akto.linear.LinearApiClient.LinearIssueContent;
import com.akto.linear.LinearApiClient.LinearIssueState;
import com.akto.linear.LinearApiClient.LinearTeam;
import com.akto.linear.LinearApiClient.LinearWorkflowState;
import com.akto.linear.LinearTicketRenderer.Finding;
import com.akto.linear.LinearTicketRenderer.Section;
import com.akto.log.LoggerMaker;
import com.akto.ticketing.ATicketIntegrationService;
import com.akto.ticketing.TicketSyncScheduler;
import com.akto.util.Constants;
import com.akto.util.Pair;
import com.akto.util.enums.GlobalEnums;
import com.akto.util.enums.GlobalEnums.Severity;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.Updates;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.AllArgsConstructor;
import lombok.NoArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.bson.conversions.Bson;

@NoArgsConstructor
public class LinearIntegrationService extends ATicketIntegrationService<LinearIntegration> {

    private static final LoggerMaker logger = new LoggerMaker(LinearIntegrationService.class,
        LoggerMaker.LogDb.DASHBOARD);

    private static final String PRIORITY_NONE = "0";
    private static final String PRIORITY_URGENT = "1";
    private static final String PRIORITY_HIGH = "2";
    private static final String PRIORITY_MEDIUM = "3";
    private static final String PRIORITY_LOW = "4";

    private static final List<String> PRIORITY_VALUES = Arrays.asList(PRIORITY_NONE, PRIORITY_URGENT,
        PRIORITY_HIGH, PRIORITY_MEDIUM, PRIORITY_LOW);
    private static final List<String> MAPPED_SEVERITIES = Arrays.asList(Severity.CRITICAL.name(),
        Severity.HIGH.name(), Severity.MEDIUM.name(), Severity.LOW.name());
    private static final Map<String, String> DEFAULT_SEVERITY_TO_PRIORITY = new HashMap<>();
    static final int MAX_DESCRIPTION_LENGTH = 250000;
    private static final String CODE_FENCE = "```";
    private static final String TRUNCATION_NOTE =
        "\n\n> Truncated to fit Linear's description limit. The full finding is in Akto.\n";
    private static final String MARKDOWN_CONTENT_TYPE = "text/markdown";
    private static final int MAX_CONVERSATION_TURNS = 100;
    static final int MAX_TICKETS_PER_UPDATE = 25;
    static final String CREATED_VIA_LINKED = "LINKED";
    private static final String ANY_TICKET_ID_PATTERN = "^[A-Za-z0-9]+-\\d+$";
    private static final int MAX_TEMPLATE_SECTIONS = 40;
    private static final int MAX_CUSTOM_SECTIONS = 10;
    private static final int MAX_CUSTOM_HEADING_LENGTH = 200;
    private static final int MAX_CUSTOM_BODY_LENGTH = 10000;
    private static final int MAX_TITLE_FORMAT_LENGTH = 500;

    static {
        DEFAULT_SEVERITY_TO_PRIORITY.put(Severity.CRITICAL.name(), PRIORITY_URGENT);
        DEFAULT_SEVERITY_TO_PRIORITY.put(Severity.HIGH.name(), PRIORITY_HIGH);
        DEFAULT_SEVERITY_TO_PRIORITY.put(Severity.MEDIUM.name(), PRIORITY_MEDIUM);
        DEFAULT_SEVERITY_TO_PRIORITY.put(Severity.LOW.name(), PRIORITY_LOW);
    }

    private String apiToken;
    private final Map<String, List<LinearWorkflowState>> teamStatesCache = new HashMap<>();

    public LinearIntegrationService(String apiToken) {
        this.apiToken = apiToken;
    }

    public LinearIntegration saveApiKey() throws Exception {
        if (StringUtils.isBlank(apiToken)) {
            throw new Exception("Please enter a valid Linear API key.");
        }

        String token = apiToken.trim();
        Map<String, String> workspaceTeams = toTeamsMap(LinearApiClient.fetchTeams(token));

        Map<String, LinearTeamMapping> retainedTeams = new LinkedHashMap<>();
        LinearIntegration existing = LinearIntegrationDao.instance.findOne(new BasicDBObject());
        if (existing != null && existing.getTeamMappings() != null) {
            existing.getTeamMappings().forEach((teamId, mapping) -> {
                String teamName = workspaceTeams.get(teamId);
                if (teamName != null) {
                    mapping.setTeamName(teamName);
                    retainedTeams.put(teamId, mapping);
                }
            });
        }

        return upsertIntegration(token, retainedTeams);
    }

    public LinearIntegration saveTeams(Map<String, LinearTeamMapping> requestedTeams) throws Exception {
        if (requestedTeams == null || requestedTeams.isEmpty()) {
            throw new Exception("Please add at least one team.");
        }

        LinearIntegration existing = LinearIntegrationDao.instance.findOne(new BasicDBObject());
        if (existing == null || StringUtils.isBlank(existing.getApiToken())) {
            throw new Exception("Please save your Linear API key first.");
        }

        Map<String, String> workspaceTeams = toTeamsMap(LinearApiClient.fetchTeams(existing.getApiToken()));

        Map<String, LinearTeamMapping> teamMappings = new LinkedHashMap<>();
        for (Map.Entry<String, LinearTeamMapping> entry : requestedTeams.entrySet()) {
            String teamName = workspaceTeams.get(entry.getKey());
            if (teamName == null) {
                throw new Exception("Team not found in your Linear workspace: " + entry.getKey());
            }
            teamMappings.put(entry.getKey(),
                new LinearTeamMapping(teamName, sanitizeSeverityMapping(entry.getValue())));
        }

        return upsertIntegration(existing.getApiToken(), teamMappings);
    }

    private LinearIntegration upsertIntegration(String token, Map<String, LinearTeamMapping> teamMappings) {
        int now = Context.now();
        Bson updates = Updates.combine(
            Updates.set(LinearIntegration.API_TOKEN, token),
            Updates.set(LinearIntegration.TEAM_MAPPINGS, teamMappings),
            Updates.setOnInsert(LinearIntegration.CREATED_TS, now),
            Updates.set(LinearIntegration.UPDATED_TS, now)
        );

        LinearIntegration updated = LinearIntegrationDao.instance.getMCollection().findOneAndUpdate(
            new BasicDBObject(),
            updates,
            new FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.AFTER)
        );

        logger.infoAndAddToDb("Linear integration saved with " + teamMappings.size() + " teams",
            LoggerMaker.LogDb.DASHBOARD);

        if (updated != null) {
            updated.setApiToken(null);
        }
        return updated;
    }

    static Map<String, String> sanitizeSeverityMapping(LinearTeamMapping requested) throws Exception {
        Map<String, String> sanitized = new LinkedHashMap<>();
        for (String severity : MAPPED_SEVERITIES) {
            String value = requested != null && requested.getSeverityToPriority() != null
                ? requested.getSeverityToPriority().get(severity)
                : null;
            if (value == null) {
                sanitized.put(severity, DEFAULT_SEVERITY_TO_PRIORITY.get(severity));
                continue;
            }
            if (!PRIORITY_VALUES.contains(value)) {
                throw new Exception("Invalid Linear priority for " + severity + ": " + value);
            }
            sanitized.put(severity, value);
        }
        return sanitized;
    }

    public LinearIntegration saveBiDirectionalSync(boolean enabled) throws Exception {
        LinearIntegration existing = LinearIntegrationDao.instance.findOne(new BasicDBObject());
        if (existing == null || StringUtils.isBlank(existing.getApiToken())) {
            throw new Exception("Please save your Linear API key first.");
        }
        if (enabled && (existing.getTeamMappings() == null || existing.getTeamMappings().isEmpty())) {
            throw new Exception("Please add at least one team before enabling sync.");
        }

        if (enabled) {
            TicketSyncScheduler.start(GlobalEnums.TicketSource.LINEAR, LinearTicketSyncJobExecutor.SYNC_KEY);
        } else {
            TicketSyncScheduler.stop(GlobalEnums.TicketSource.LINEAR, LinearTicketSyncJobExecutor.SYNC_KEY);
        }

        LinearIntegration updated = LinearIntegrationDao.instance.getMCollection().findOneAndUpdate(
            new BasicDBObject(),
            Updates.combine(
                Updates.set(LinearIntegration.BI_DIRECTIONAL_SYNC_ENABLED, enabled),
                Updates.set(LinearIntegration.UPDATED_TS, Context.now())
            ),
            new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER)
        );
        if (updated != null) {
            updated.setApiToken(null);
        }
        return updated;
    }

    public TicketCreationResult linkExistingTicket(List<TestingIssuesId> testingIssuesIdList, String ticketRef)
        throws Exception {
        if (testingIssuesIdList == null || testingIssuesIdList.isEmpty()) {
            throw new Exception("Select at least one issue to link.");
        }
        String identifier = parseTicketIdentifier(ticketRef);

        LinearIntegration integration = fetchIntegration();
        if (integration == null || StringUtils.isBlank(integration.getApiToken())) {
            throw new Exception("Linear Integration is not configured.");
        }

        LinearIssueState ticket;
        try {
            ticket = LinearApiClient.fetchIssue(integration.getApiToken(), identifier);
        } catch (Exception e) {
            throw new Exception("Could not find Linear ticket " + identifier + ": " + e.getMessage());
        }

        Map<String, LinearTeamMapping> teamMappings = integration.getTeamMappings();
        if (teamMappings == null || !teamMappings.containsKey(ticket.getTeamId())) {
            throw new Exception("Linear ticket " + ticket.getIdentifier()
                + " belongs to a team that is not added to the Linear integration in Akto.");
        }

        List<TestingIssuesId> issueIds = testingIssuesIdList.stream().distinct().collect(Collectors.toList());
        int found = TestingRunIssuesDao.instance.findAll(Filters.in(Constants.ID, issueIds),
            Projections.include(Constants.ID)).size();
        int linkedCount = (int) TestingRunIssuesDao.instance.updateManyNoUpsert(
            Filters.and(
                Filters.in(Constants.ID, issueIds),
                Filters.in(TestingRunIssues.LINEAR_ISSUE_URL, Arrays.asList(null, ""))
            ),
            Updates.combine(
                ticketInfoUpdates(ticket.getIdentifier(), ticket.getUrl()),
                Updates.set(TestingRunIssues.TICKET_CREATED_VIA, CREATED_VIA_LINKED),
                Updates.set(TestingRunIssues.LAST_UPDATED, Context.now())
            )
        ).getModifiedCount();

        int existingCount = found - linkedCount;
        int notFoundCount = issueIds.size() - found;
        logger.infoAndAddToDb("Linked " + linkedCount + " issues to Linear ticket " + ticket.getIdentifier(),
            LoggerMaker.LogDb.DASHBOARD);
        return new TicketCreationResult(linkedCount, notFoundCount, existingCount,
            String.format("Linked %d issues to %s. Already had a Linear ticket %d. Not found %d.",
                linkedCount, ticket.getIdentifier(), existingCount, notFoundCount));
    }

    static String parseTicketIdentifier(String ticketRef) throws Exception {
        String ref = StringUtils.trimToEmpty(ticketRef);
        if (ref.contains("/issue/")) {
            ref = StringUtils.substringBefore(StringUtils.substringAfter(ref, "/issue/"), "/");
        }
        ref = StringUtils.substringBefore(StringUtils.substringBefore(ref, "?"), "#");
        if (StringUtils.isBlank(ref)) {
            throw new Exception("Enter a Linear ticket URL or key, for example ENG-123.");
        }
        return ref.toUpperCase();
    }

    public LinearIntegration fetchLinearIntegration() {
        LinearIntegration integration = LinearIntegrationDao.instance.findOne(new BasicDBObject());
        if (integration != null) {
            integration.setApiToken(null);
        }
        return integration;
    }

    public Map<String, String> fetchWorkspaceTeams() throws Exception {
        return toTeamsMap(LinearApiClient.fetchTeams(resolveApiToken()));
    }

    public Map<String, String> createTeam(String teamName, String teamKey) throws Exception {
        if (StringUtils.isBlank(teamName)) {
            throw new Exception("Please enter a team name.");
        }

        LinearTeam team = LinearApiClient.createTeam(resolveApiToken(), teamName.trim(), StringUtils.trimToNull(teamKey));
        logger.infoAndAddToDb("Created Linear team " + team.getKey(), LoggerMaker.LogDb.DASHBOARD);

        Map<String, String> created = new LinkedHashMap<>();
        created.put(team.getId(), team.getDisplayName());
        return created;
    }

    public void removeIntegration() throws Exception {
        try {
            TicketSyncScheduler.stop(GlobalEnums.TicketSource.LINEAR, LinearTicketSyncJobExecutor.SYNC_KEY);
            LinearIntegrationDao.instance.getMCollection().deleteOne(new BasicDBObject());
            logger.infoAndAddToDb("Linear integration removed successfully", LoggerMaker.LogDb.DASHBOARD);
        } catch (Exception e) {
            logger.errorAndAddToDb("Error removing Linear integration: " + e.getMessage(),
                LoggerMaker.LogDb.DASHBOARD);
            throw new Exception("Failed to remove Linear integration. Please try again.");
        }
    }

    private String resolveApiToken() throws Exception {
        if (StringUtils.isNotBlank(apiToken)) {
            return apiToken.trim();
        }

        LinearIntegration existing = LinearIntegrationDao.instance.findOne(new BasicDBObject());
        if (existing == null || StringUtils.isBlank(existing.getApiToken())) {
            throw new Exception("Please enter a valid Linear API key.");
        }
        return existing.getApiToken();
    }

    private static Map<String, String> toTeamsMap(List<LinearTeam> teams) {
        Map<String, String> teamsMap = new LinkedHashMap<>();
        for (LinearTeam team : teams) {
            teamsMap.put(team.getId(), team.getDisplayName());
        }
        return teamsMap;
    }

    static int resolvePriority(Map<String, LinearTeamMapping> teamMappings, String teamId, Severity severity) {
        LinearTeamMapping mapping = teamMappings == null ? null : teamMappings.get(teamId);
        return resolvePriority(mapping == null ? null : mapping.getSeverityToPriority(), severity);
    }

    static int resolvePriority(Map<String, String> severityToPriority, Severity severity) {
        String value = severityToPriority == null ? null : severityToPriority.get(severity.name());
        if (value == null) {
            value = DEFAULT_SEVERITY_TO_PRIORITY.getOrDefault(severity.name(), PRIORITY_NONE);
        }
        return Integer.parseInt(value);
    }

    @Override
    protected String getIntegrationName() {
        return GlobalEnums.TicketSource.LINEAR.name();
    }

    @Override
    protected String getTicketUrlFieldName() {
        return TestingRunIssues.LINEAR_ISSUE_URL;
    }

    @Override
    protected GlobalEnums.TicketSource getTicketSource() {
        return GlobalEnums.TicketSource.LINEAR;
    }

    @Override
    protected LinearIntegration fetchIntegration() {
        return LinearIntegrationDao.instance.findOne(new BasicDBObject());
    }

    @Override
    protected String validateAndGetProjectIdentifier(LinearIntegration integration, String teamId) throws Exception {
        if (StringUtils.isBlank(teamId)) {
            throw new Exception("Team is required.");
        }

        Map<String, LinearTeamMapping> teamMappings = integration.getTeamMappings();
        if (teamMappings == null || teamMappings.isEmpty()) {
            throw new Exception("No Linear teams configured.");
        }

        if (!teamMappings.containsKey(teamId)) {
            throw new Exception("Invalid Linear team: " + teamId);
        }

        return teamId;
    }

    @Override
    protected String getAuthenticationToken(LinearIntegration integration) {
        return integration.getApiToken();
    }

    @Override
    protected String getExistingTicketUrl(TestingRunIssues issue) {
        return issue.getLinearIssueUrl();
    }

    @Override
    protected TicketInfo createTicketForIssue(LinearIntegration integration, String authToken,
        TestingIssuesId issueId, Info testInfo, TestingRunResult testingRunResult, Severity severity,
        String teamId, String workItemType, String aktoDashboardHost) {

        try {
            RenderedTicket ticket = render(integration, null, authToken, testInfo, testingRunResult, severity,
                aktoDashboardHost);

            LinearIssue issue = LinearApiClient.createIssue(authToken, teamId, ticket.title, ticket.description,
                resolvePriority(integration.getTeamMappings(), teamId, severity),
                resolveInitialStateId(authToken, teamId, issueId));

            linkAktoIssue(authToken, issue, ticket.aktoIssueUrl, testInfo, severity);

            return new TicketInfo(issue.getIdentifier(), issue.getUrl());
        } catch (Exception e) {
            logger.errorAndAddToDb("Exception creating Linear issue: " + e.getMessage(),
                LoggerMaker.LogDb.DASHBOARD);
            return null;
        }
    }

    @AllArgsConstructor
    private static final class RenderedTicket {
        private final String title;
        private final String description;
        private final String aktoIssueUrl;
    }

    private RenderedTicket render(LinearIntegration integration, LinearTicketTemplate override, String authToken,
        Info testInfo, TestingRunResult testingRunResult, Severity severity, String aktoDashboardHost) {
        String conversationId = conversationIdOf(testingRunResult);
        LinearTicketTemplate template = override != null ? override : templateOf(integration, conversationId != null);
        Finding finding = buildFinding(template, conversationId, testInfo, testingRunResult, severity,
            aktoDashboardHost);
        String title = LinearTicketRenderer.title(template, finding);
        List<Section> sections = LinearTicketRenderer.sections(template, finding);
        LinearTicketRenderer.allocate(sections);
        String description = LinearTicketRenderer.compose(sections,
            uploadDetailsFile(authToken, title, finding, sections), finding.getAktoIssueUrl());
        return new RenderedTicket(title, description, finding.getAktoIssueUrl());
    }

    public TicketCreationResult updateTickets(List<TestingIssuesId> testingIssuesIdList, String teamId,
        LinearTicketTemplate requestedTemplate, boolean dryRun, String aktoDashboardHost) throws Exception {
        List<TestingIssuesId> issueIds = testingIssuesIdList == null ? new ArrayList<>()
            : testingIssuesIdList.stream().distinct().collect(Collectors.toList());
        if (issueIds.isEmpty() && StringUtils.isBlank(teamId)) {
            throw new Exception("Pass a team, or the issues whose Linear tickets should be updated.");
        }

        LinearIntegration integration = configuredIntegration();
        String authToken = integration.getApiToken();
        LinearTicketTemplate template = requestedTemplate == null ? null : sanitizeTemplate(requestedTemplate);

        Bson filter = Filters.and(ticketsFilter(integration, authToken, issueIds, teamId),
            Filters.ne(TestingRunIssues.TICKET_CREATED_VIA, CREATED_VIA_LINKED));

        long matching = countMatching(filter, issueIds);
        if (dryRun) {
            int missing = issueIds.isEmpty() ? 0 : (int) Math.max(0, issueIds.size() - matching);
            return new TicketCreationResult((int) Math.min(matching, MAX_TICKETS_PER_UPDATE), 0, missing,
                String.format("%d Akto-created Linear tickets match; %d would be updated per call (up to %d). "
                    + "Skipped %d (no Akto-created Linear ticket). Nothing was changed.",
                    matching, Math.min(matching, MAX_TICKETS_PER_UPDATE), MAX_TICKETS_PER_UPDATE, missing));
        }
        List<TestingRunIssues> issues = TestingRunIssuesDao.instance.findAll(filter, 0, MAX_TICKETS_PER_UPDATE,
            Sorts.ascending(TestingRunIssues.TICKET_LAST_UPDATED_AT));
        Map<String, Info> infoByTest = fetchTestInfo(
            issues.stream().map(TestingRunIssues::getId).collect(Collectors.toList()));

        int updated = 0;
        int failed = 0;
        for (TestingRunIssues issue : issues) {
            try {
                TestingRunResult testingRunResult = findTestingRunResult(issue.getId());
                Info testInfo = infoByTest.get(issue.getId().getTestSubCategory());
                if (testingRunResult == null || testInfo == null) {
                    throw new Exception("Test result or test details not found");
                }
                RenderedTicket ticket = render(integration, template, authToken, testInfo, testingRunResult,
                    issue.getSeverity() != null ? issue.getSeverity() : Severity.HIGH, aktoDashboardHost);
                LinearIssueState linearIssue = LinearApiClient.fetchIssue(authToken, issue.getTicketId());
                LinearApiClient.updateIssueContent(authToken, linearIssue.getId(), ticket.title, ticket.description);
                TestingRunIssuesDao.instance.updateOneNoUpsert(Filters.eq(Constants.ID, issue.getId()),
                    Updates.set(TestingRunIssues.TICKET_LAST_UPDATED_AT, Context.now()));
                updated++;
            } catch (Exception e) {
                logger.errorAndAddToDb("Error updating Linear ticket " + issue.getTicketId() + " for issue "
                    + issue.getId() + ": " + e.getMessage(), LoggerMaker.LogDb.DASHBOARD);
                failed++;
            }
        }

        int skipped = issueIds.isEmpty() ? 0 : (int) Math.max(0, issueIds.size() - matching);
        long remaining = matching - issues.size();
        String message = String.format(
            "Updated %d tickets. Failed %d. Skipped %d (no Akto-created Linear ticket).", updated, failed, skipped);
        if (remaining > 0) {
            message += String.format(" %d more matching tickets were not updated in this call: call again.", remaining);
        }
        return new TicketCreationResult(updated, failed, skipped, message);
    }

    private String ticketIdPattern(LinearIntegration integration, String authToken, String teamId) throws Exception {
        if (StringUtils.isBlank(teamId)) {
            return ANY_TICKET_ID_PATTERN;
        }
        validateAndGetProjectIdentifier(integration, teamId);
        String teamKey = LinearApiClient.fetchTeams(authToken).stream()
            .filter(team -> teamId.equals(team.getId()))
            .map(LinearTeam::getKey)
            .findFirst()
            .orElseThrow(() -> new Exception("Linear team " + teamId + " was not found in the workspace."));
        return "^" + Pattern.quote(teamKey) + "-\\d+$";
    }

    public LinearIssueContent fetchTicket(List<TestingIssuesId> testingIssuesIdList) throws Exception {
        LinearIntegration integration = configuredIntegration();
        TestingRunIssues issue = ticketedIssue(testingIssuesIdList);
        return LinearApiClient.fetchIssueContent(integration.getApiToken(), issue.getTicketId());
    }

    public TicketCreationResult editTickets(List<TestingIssuesId> testingIssuesIdList, String teamId, String title,
        List<LinearTicketSection> sectionsToSet, List<String> sectionsToRemove, boolean dryRun) throws Exception {
        List<TestingIssuesId> issueIds = testingIssuesIdList == null ? new ArrayList<>()
            : testingIssuesIdList.stream().distinct().collect(Collectors.toList());
        if (issueIds.isEmpty() && StringUtils.isBlank(teamId)) {
            throw new Exception("Pass a team, or the issues whose Linear tickets should be edited.");
        }
        Map<String, String> toSet = sanitizeSectionEdits(sectionsToSet);
        List<String> toRemove = sectionsToRemove == null ? new ArrayList<>() : sectionsToRemove.stream()
            .filter(StringUtils::isNotBlank).map(String::trim).distinct().collect(Collectors.toList());
        String newTitle = StringUtils.trimToNull(title);
        if (newTitle != null && (issueIds.size() != 1 || StringUtils.isNotBlank(teamId))) {
            throw new Exception("A new title can only be set on one ticket at a time.");
        }
        if (toSet.isEmpty() && toRemove.isEmpty() && newTitle == null) {
            throw new Exception("Pass sections to add or change, sections to remove, or a new title.");
        }

        LinearIntegration integration = configuredIntegration();
        String authToken = integration.getApiToken();
        Bson filter = ticketsFilter(integration, authToken, issueIds, teamId);
        long matching = countMatching(filter, issueIds);
        List<TestingRunIssues> issues = TestingRunIssuesDao.instance.findAll(filter, 0, MAX_TICKETS_PER_UPDATE,
            Sorts.ascending(TestingRunIssues.TICKET_LAST_UPDATED_AT));
        int skipped = issueIds.isEmpty() ? 0 : (int) Math.max(0, issueIds.size() - matching);

        List<String> edited = new ArrayList<>();
        List<String> unchanged = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (TestingRunIssues issue : issues) {
            try {
                LinearIssueContent current = LinearApiClient.fetchIssueContent(authToken, issue.getTicketId());
                LinearTicketSectionEditor.Result result = LinearTicketSectionEditor.apply(current.getDescription(),
                    toSet, toRemove);
                boolean titleChanged = newTitle != null && !newTitle.equals(current.getTitle());
                if (!result.isChanged() && !titleChanged) {
                    unchanged.add(current.getIdentifier());
                    continue;
                }
                if (result.getDescription().length() > MAX_DESCRIPTION_LENGTH) {
                    throw new Exception("the edited description would be " + result.getDescription().length()
                        + " characters; Linear allows " + MAX_DESCRIPTION_LENGTH);
                }
                edited.add(current.getIdentifier() + describeSectionEdit(result, titleChanged));
                if (!dryRun) {
                    LinearApiClient.updateIssueContent(authToken, current.getId(), titleChanged ? newTitle : null,
                        result.isChanged() ? result.getDescription() : null);
                    TestingRunIssuesDao.instance.updateOneNoUpsert(Filters.eq(Constants.ID, issue.getId()),
                        Updates.set(TestingRunIssues.TICKET_LAST_UPDATED_AT, Context.now()));
                }
            } catch (Exception e) {
                logger.errorAndAddToDb("Error editing Linear ticket " + issue.getTicketId() + ": " + e.getMessage(),
                    LoggerMaker.LogDb.DASHBOARD);
                failed.add(issue.getTicketId() + " (" + e.getMessage() + ")");
            }
        }

        StringBuilder message = new StringBuilder(dryRun ? "Preview, nothing was changed. Would edit " : "Edited ")
            .append(edited.size()).append(" tickets");
        if (!edited.isEmpty()) {
            message.append(": ").append(String.join("; ", edited));
        }
        message.append(". Already up to date ").append(unchanged.size());
        if (!unchanged.isEmpty()) {
            message.append(" (").append(String.join(", ", unchanged)).append(")");
        }
        message.append(". Failed ").append(failed.size());
        if (!failed.isEmpty()) {
            message.append(": ").append(String.join("; ", failed));
        }
        message.append(". Skipped ").append(skipped).append(" (no Linear ticket).");
        long remaining = matching - issues.size();
        if (remaining > 0) {
            message.append(" ").append(remaining).append(" more matching tickets were not ")
                .append(dryRun ? "checked" : "edited").append(" in this call: call again.");
        }
        return new TicketCreationResult(edited.size(), failed.size(), skipped, message.toString());
    }

    private static Map<String, String> sanitizeSectionEdits(List<LinearTicketSection> sectionsToSet) throws Exception {
        Map<String, String> sections = new LinkedHashMap<>();
        if (sectionsToSet == null) {
            return sections;
        }
        if (sectionsToSet.size() > MAX_CUSTOM_SECTIONS) {
            throw new Exception("You can add or change at most " + MAX_CUSTOM_SECTIONS + " sections at a time.");
        }
        for (LinearTicketSection section : sectionsToSet) {
            String heading = section == null ? "" : StringUtils.trimToEmpty(section.getHeading());
            String body = section == null ? "" : StringUtils.trimToEmpty(section.getBody());
            if (heading.isEmpty() || body.isEmpty()) {
                throw new Exception("Every section to add or change needs a heading and text.");
            }
            if (heading.length() > MAX_CUSTOM_HEADING_LENGTH || body.length() > MAX_CUSTOM_BODY_LENGTH) {
                throw new Exception("A section can have a heading of up to " + MAX_CUSTOM_HEADING_LENGTH
                    + " characters and text of up to " + MAX_CUSTOM_BODY_LENGTH + " characters.");
            }
            sections.put(heading, body);
        }
        return sections;
    }

    private static String describeSectionEdit(LinearTicketSectionEditor.Result result, boolean titleChanged) {
        List<String> parts = new ArrayList<>();
        if (!result.getAdded().isEmpty()) {
            parts.add("added " + String.join(", ", result.getAdded()));
        }
        if (!result.getReplaced().isEmpty()) {
            parts.add("changed " + String.join(", ", result.getReplaced()));
        }
        if (!result.getRemoved().isEmpty()) {
            parts.add("removed " + String.join(", ", result.getRemoved()));
        }
        if (!result.getMissing().isEmpty()) {
            parts.add("not present " + String.join(", ", result.getMissing()));
        }
        if (titleChanged) {
            parts.add("new title");
        }
        return " (" + String.join("; ", parts) + ")";
    }

    private static long countMatching(Bson filter, List<TestingIssuesId> issueIds) {
        if (issueIds.isEmpty()) {
            return TestingRunIssuesDao.instance.count(filter);
        }
        return TestingRunIssuesDao.instance.findAll(filter, Projections.include(Constants.ID)).size();
    }

    private Bson ticketsFilter(LinearIntegration integration, String authToken, List<TestingIssuesId> issueIds,
        String teamId) throws Exception {
        List<Bson> filters = new ArrayList<>(Arrays.asList(
            Filters.eq(TestingRunIssues.TICKET_SOURCE, GlobalEnums.TicketSource.LINEAR.name()),
            Filters.regex(TestingRunIssues.TICKET_ID, ticketIdPattern(integration, authToken, teamId))));
        if (!issueIds.isEmpty()) {
            filters.add(Filters.in(Constants.ID, issueIds));
        }
        return Filters.and(filters);
    }

    private LinearIntegration configuredIntegration() throws Exception {
        LinearIntegration integration = fetchIntegration();
        if (integration == null || StringUtils.isBlank(integration.getApiToken())) {
            throw new Exception("Linear Integration is not configured.");
        }
        return integration;
    }

    private static TestingRunIssues ticketedIssue(List<TestingIssuesId> testingIssuesIdList) throws Exception {
        if (testingIssuesIdList == null || testingIssuesIdList.size() != 1) {
            throw new Exception("Pass exactly one issue.");
        }
        TestingRunIssues issue = TestingRunIssuesDao.instance.findOne(
            Filters.eq(Constants.ID, testingIssuesIdList.get(0)));
        if (issue == null) {
            throw new Exception("Issue not found.");
        }
        if (StringUtils.isBlank(issue.getLinearIssueUrl()) || StringUtils.isBlank(issue.getTicketId())) {
            throw new Exception("This issue has no Linear ticket.");
        }
        return issue;
    }

    private String uploadDetailsFile(String authToken, String title, Finding finding, List<Section> sections) {
        if (!LinearTicketRenderer.hasFileSections(sections)) {
            return null;
        }
        try {
            String assetUrl = LinearApiClient.uploadFile(authToken, LinearTicketRenderer.DETAILS_FILE_NAME,
                MARKDOWN_CONTENT_TYPE,
                LinearTicketRenderer.fileContent(title, finding, sections).getBytes(StandardCharsets.UTF_8));
            return "[" + LinearTicketRenderer.DETAILS_FILE_NAME + "](" + assetUrl + ")";
        } catch (Exception e) {
            logger.errorAndAddToDb("Could not attach " + LinearTicketRenderer.DETAILS_FILE_NAME
                + " to the Linear ticket, linking to Akto instead: " + e.getMessage(), LoggerMaker.LogDb.DASHBOARD);
            return null;
        }
    }

    private Finding buildFinding(LinearTicketTemplate template, String conversationId, Info testInfo,
        TestingRunResult testingRunResult, Severity severity, String aktoDashboardHost) {
        Pair<String, String> endpointDetails = getEndpointDetails(testingRunResult.getApiInfoKey().getUrl());
        return Finding.builder()
            .testInfo(testInfo)
            .testingRunResult(testingRunResult)
            .severity(severity)
            .method(testingRunResult.getApiInfoKey().getMethod().name())
            .host(endpointDetails.getFirst())
            .endpoint(endpointDetails.getSecond())
            .aktoIssueUrl(StringUtils.isNotBlank(aktoDashboardHost)
                ? aktoDashboardHost + "/dashboard/issues?result=" + testingRunResult.getId().toHexString()
                : null)
            .conversations(conversationId != null && LinearTicketRenderer.needsConversations(template)
                ? fetchConversations(conversationId) : null)
            .testRunName(LinearTicketRenderer.needsTestRunName(template) ? fetchTestRunName(testingRunResult) : null)
            .build();
    }

    private static String conversationIdOf(TestingRunResult testingRunResult) {
        if (testingRunResult.getTestResults() == null) {
            return null;
        }
        return testingRunResult.getTestResults().stream()
            .filter(result -> result instanceof TestResult)
            .map(result -> ((TestResult) result).getConversationId())
            .filter(StringUtils::isNotBlank)
            .findFirst()
            .orElse(null);
    }

    private static List<AgentConversationResult> fetchConversations(String conversationId) {
        try {
            return AgentConversationResultDao.instance.findAll(
                Filters.eq(GenericAgentConversation._CONVERSATION_ID, conversationId), 0, MAX_CONVERSATION_TURNS,
                Sorts.ascending(GenericAgentConversation._LAST_UPDATED_AT, GenericAgentConversation._TIMESTAMP));
        } catch (Exception e) {
            logger.errorAndAddToDb("Could not load red-team conversation " + conversationId + " for Linear: "
                + e.getMessage(), LoggerMaker.LogDb.DASHBOARD);
            return null;
        }
    }

    private static String fetchTestRunName(TestingRunResult testingRunResult) {
        if (testingRunResult.getTestRunId() == null) {
            return null;
        }
        TestingRun testingRun = TestingRunDao.instance.findOne(
            Filters.eq(Constants.ID, testingRunResult.getTestRunId()), Projections.include(TestingRun.NAME));
        return testingRun == null ? null : testingRun.getName();
    }

    static LinearTicketTemplate templateOf(LinearIntegration integration, boolean agentic) {
        LinearTicketTemplate saved = integration == null ? null : integration.getTicketTemplate();
        if (saved == null || saved.getSections() == null || saved.getSections().isEmpty()) {
            return agentic ? LinearTicketTemplate.agenticTemplate() : LinearTicketTemplate.defaultTemplate();
        }
        Set<LinearTicketSection.Type> present = saved.getSections().stream()
            .map(LinearTicketSection::getType)
            .collect(Collectors.toSet());
        List<LinearTicketSection> sections = new ArrayList<>(saved.getSections());
        LinearTicketTemplate.defaultTemplate().getSections().stream()
            .filter(section -> !present.contains(section.getType()))
            .forEach(section -> sections.add(new LinearTicketSection(section.getType(), false)));
        return new LinearTicketTemplate(
            StringUtils.defaultIfBlank(saved.getTitleFormat(), LinearTicketTemplate.DEFAULT_TITLE_FORMAT),
            sections);
    }

    static LinearTicketTemplate sanitizeTemplate(LinearTicketTemplate requested) throws Exception {
        if (requested == null || requested.getSections() == null || requested.getSections().isEmpty()) {
            throw new Exception("The ticket template needs at least one section.");
        }
        if (requested.getSections().size() > MAX_TEMPLATE_SECTIONS) {
            throw new Exception("A ticket template can have at most " + MAX_TEMPLATE_SECTIONS + " sections.");
        }
        String titleFormat = StringUtils.defaultIfBlank(StringUtils.trim(requested.getTitleFormat()),
            LinearTicketTemplate.DEFAULT_TITLE_FORMAT);
        if (titleFormat.length() > MAX_TITLE_FORMAT_LENGTH) {
            throw new Exception("The title format can be at most " + MAX_TITLE_FORMAT_LENGTH + " characters.");
        }

        Set<LinearTicketSection.Type> seen = new HashSet<>();
        int customCount = 0;
        List<LinearTicketSection> sections = new ArrayList<>();
        for (LinearTicketSection section : requested.getSections()) {
            if (section == null || section.getType() == null) {
                throw new Exception("Every ticket template section needs a type.");
            }
            if (section.getType() != LinearTicketSection.Type.CUSTOM) {
                if (!seen.add(section.getType())) {
                    throw new Exception("Section " + section.getType() + " is added more than once.");
                }
                sections.add(new LinearTicketSection(section.getType(), section.isEnabled()));
                continue;
            }
            if (++customCount > MAX_CUSTOM_SECTIONS) {
                throw new Exception("You can add at most " + MAX_CUSTOM_SECTIONS + " of your own sections.");
            }
            String heading = StringUtils.trimToEmpty(section.getHeading());
            String body = StringUtils.trimToEmpty(section.getBody());
            if (heading.isEmpty() && body.isEmpty()) {
                throw new Exception("Your own sections need a heading or some text.");
            }
            if (heading.length() > MAX_CUSTOM_HEADING_LENGTH || body.length() > MAX_CUSTOM_BODY_LENGTH) {
                throw new Exception("Your own sections can have a heading of up to " + MAX_CUSTOM_HEADING_LENGTH
                    + " characters and text of up to " + MAX_CUSTOM_BODY_LENGTH + " characters.");
            }
            sections.add(new LinearTicketSection(LinearTicketSection.Type.CUSTOM, section.isEnabled(), heading, body));
        }
        return new LinearTicketTemplate(titleFormat, sections);
    }

    public LinearIntegration saveTicketTemplate(LinearTicketTemplate requested) throws Exception {
        LinearIntegration existing = LinearIntegrationDao.instance.findOne(new BasicDBObject());
        if (existing == null || StringUtils.isBlank(existing.getApiToken())) {
            throw new Exception("Please save your Linear API key first.");
        }

        Bson templateUpdate = requested == null
            ? Updates.unset(LinearIntegration.TICKET_TEMPLATE)
            : Updates.set(LinearIntegration.TICKET_TEMPLATE, sanitizeTemplate(requested));
        LinearIntegration updated = LinearIntegrationDao.instance.getMCollection().findOneAndUpdate(
            new BasicDBObject(),
            Updates.combine(templateUpdate, Updates.set(LinearIntegration.UPDATED_TS, Context.now())),
            new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER)
        );
        if (updated != null) {
            updated.setApiToken(null);
        }
        return updated;
    }

    private String resolveInitialStateId(String authToken, String teamId, TestingIssuesId issueId) {
        try {
            TestingRunIssues aktoIssue = TestingRunIssuesDao.instance.findOne(Filters.eq(Constants.ID, issueId),
                Projections.include(TestingRunIssues.TEST_RUN_ISSUES_STATUS));
            GlobalEnums.TestRunIssueStatus status = aktoIssue != null && aktoIssue.getTestRunIssueStatus() != null
                ? aktoIssue.getTestRunIssueStatus() : GlobalEnums.TestRunIssueStatus.OPEN;
            List<LinearWorkflowState> states = teamStatesCache.get(teamId);
            if (states == null) {
                states = LinearApiClient.fetchTeamStates(authToken, teamId);
                teamStatesCache.put(teamId, states);
            }
            return LinearStatusMapping.targetState(states, status).map(LinearWorkflowState::getId).orElse(null);
        } catch (Exception e) {
            logger.errorAndAddToDb("Could not resolve Linear state for issue " + issueId + ": " + e.getMessage(),
                LoggerMaker.LogDb.DASHBOARD);
            return null;
        }
    }

    private void linkAktoIssue(String authToken, LinearIssue issue, String aktoIssueUrl, Info testInfo,
        Severity severity) {
        if (StringUtils.isBlank(aktoIssueUrl)) {
            return;
        }

        try {
            LinearApiClient.createAttachment(authToken, issue.getId(), "Open in Akto", testInfo.getName(),
                aktoIssueUrl, new BasicDBObject("severity", severity.name()));
        } catch (Exception e) {
            logger.errorAndAddToDb("Linear issue " + issue.getIdentifier()
                + " created, but linking it to Akto failed: " + e.getMessage(), LoggerMaker.LogDb.DASHBOARD);
        }
    }

    static String buildDescription(Info testInfo, TestingRunResult testingRunResult, Severity severity,
        String method, Pair<String, String> endpointDetails, String aktoIssueUrl) {
        Finding finding = Finding.builder()
            .testInfo(testInfo)
            .testingRunResult(testingRunResult)
            .severity(severity)
            .method(method)
            .host(endpointDetails.getFirst())
            .endpoint(endpointDetails.getSecond())
            .aktoIssueUrl(aktoIssueUrl)
            .build();
        List<Section> sections = LinearTicketRenderer.sections(LinearTicketTemplate.defaultTemplate(), finding);
        LinearTicketRenderer.allocate(sections);
        return LinearTicketRenderer.compose(sections, null, aktoIssueUrl);
    }

    static String fitToLinearLimit(String description) {
        if (description.length() <= MAX_DESCRIPTION_LENGTH) {
            return description; 
        }
        int end = MAX_DESCRIPTION_LENGTH - TRUNCATION_NOTE.length() - CODE_FENCE.length() - 1;
        if (Character.isHighSurrogate(description.charAt(end - 1))) {
            end--;
        }
        StringBuilder truncated = new StringBuilder(description.substring(0, end));
        if (StringUtils.countMatches(truncated, CODE_FENCE) % 2 == 1) {
            truncated.append('\n').append(CODE_FENCE);
        }
        return truncated.append(TRUNCATION_NOTE).toString();
    }
}
