package com.akto.linear;

import com.akto.dao.LinearIntegrationDao;
import com.akto.dao.test_editor.YamlTemplateDao;
import com.akto.dao.testing.AgentConversationResultDao;
import com.akto.dao.testing.TestingRunDao;
import com.akto.dao.testing.TestingRunResultDao;
import com.akto.dao.testing.VulnerableTestingRunResultDao;
import com.akto.dao.testing_run_findings.TestingRunIssuesDao;
import com.akto.dao.context.Context;
import com.akto.dto.linear_integration.LinearIntegration;
import com.akto.dto.linear_integration.LinearTeamMapping;
import com.akto.dto.linear_integration.LinearTicketSection;
import com.akto.dto.linear_integration.LinearTicketTemplate;
import com.akto.dto.test_editor.YamlTemplate;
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
import com.akto.linear.LinearApiClient.LinearIssueState;
import com.akto.linear.LinearApiClient.LinearTeam;
import com.akto.linear.LinearApiClient.LinearWorkflowState;
import com.akto.linear.LinearTicketRenderer.Finding;
import com.akto.linear.LinearTicketRenderer.Section;
import com.akto.linear.LinearTicketSamples.Sample;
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
import java.util.stream.Collectors;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;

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
            integration.setTicketTemplate(templateOf(integration));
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
            LinearTicketTemplate template = templateOf(integration);
            Finding finding = buildFinding(template, testInfo, testingRunResult, severity, aktoDashboardHost);
            String title = LinearTicketRenderer.title(template, finding);
            List<Section> sections = LinearTicketRenderer.sections(template, finding);
            LinearTicketRenderer.allocate(sections);
            String description = LinearTicketRenderer.compose(sections,
                uploadDetailsFile(authToken, title, finding, sections), finding.getAktoIssueUrl());

            LinearIssue issue = LinearApiClient.createIssue(authToken, teamId, title, description,
                resolvePriority(integration.getTeamMappings(), teamId, severity),
                resolveInitialStateId(authToken, teamId, issueId));

            linkAktoIssue(authToken, issue, finding.getAktoIssueUrl(), testInfo, severity);

            return new TicketInfo(issue.getIdentifier(), issue.getUrl());
        } catch (Exception e) {
            logger.errorAndAddToDb("Exception creating Linear issue: " + e.getMessage(),
                LoggerMaker.LogDb.DASHBOARD);
            return null;
        }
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

    private Finding buildFinding(LinearTicketTemplate template, Info testInfo, TestingRunResult testingRunResult,
        Severity severity, String aktoDashboardHost) {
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
            .conversations(LinearTicketRenderer.needsConversations(template)
                ? fetchConversations(testingRunResult) : null)
            .testRunName(LinearTicketRenderer.needsTestRunName(template) ? fetchTestRunName(testingRunResult) : null)
            .build();
    }

    private static List<AgentConversationResult> fetchConversations(TestingRunResult testingRunResult) {
        if (testingRunResult.getTestResults() == null) {
            return null;
        }
        String conversationId = testingRunResult.getTestResults().stream()
            .filter(result -> result instanceof TestResult)
            .map(result -> ((TestResult) result).getConversationId())
            .filter(StringUtils::isNotBlank)
            .findFirst()
            .orElse(null);
        if (conversationId == null) {
            return null;
        }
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

    static LinearTicketTemplate templateOf(LinearIntegration integration) {
        LinearTicketTemplate saved = integration == null ? null : integration.getTicketTemplate();
        if (saved == null || saved.getSections() == null || saved.getSections().isEmpty()) {
            return LinearTicketTemplate.defaultTemplate();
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
            updated.setTicketTemplate(templateOf(updated));
        }
        return updated;
    }

    public TicketPreview previewTicket(LinearTicketTemplate requested, String findingRef, Sample sample,
        String aktoDashboardHost) throws Exception {
        LinearTicketTemplate template = requested == null ? templateOf(fetchIntegration()) : sanitizeTemplate(requested);
        Finding finding;
        String resultHexId = null;
        if (sample != null) {
            finding = LinearTicketSamples.finding(sample, aktoDashboardHost);
        } else {
            TestingRunResult testingRunResult = resolvePreviewResult(findingRef);
            TestingRunIssues issue = TestingRunIssuesDao.instance.findOne(Filters.eq(Constants.ID,
                new TestingIssuesId(testingRunResult.getApiInfoKey(), GlobalEnums.TestErrorSource.AUTOMATED_TESTING,
                    testingRunResult.getTestSubType())));
            Severity severity = issue != null && issue.getSeverity() != null ? issue.getSeverity() : Severity.HIGH;

            YamlTemplate yamlTemplate = YamlTemplateDao.instance.findOne(
                Filters.eq(Constants.ID, testingRunResult.getTestSubType()), Projections.include(YamlTemplate.INFO));
            if (yamlTemplate == null || yamlTemplate.getInfo() == null) {
                throw new Exception("Test template not found for " + testingRunResult.getTestSubType() + ".");
            }
            finding = buildFinding(template, yamlTemplate.getInfo(), testingRunResult, severity, aktoDashboardHost);
            resultHexId = testingRunResult.getId().toHexString();
        }

        List<Section> sections = LinearTicketRenderer.sections(template, finding);
        LinearTicketRenderer.allocate(sections);
        String description = LinearTicketRenderer.compose(sections,
            "`" + LinearTicketRenderer.DETAILS_FILE_NAME + "`", finding.getAktoIssueUrl());
        List<String> fileSections = sections.stream().filter(Section::isAsFile).map(Section::getHeading)
            .collect(Collectors.toList());
        List<Integer> fileSectionIndexes = sections.stream().filter(Section::isAsFile)
            .map(Section::getTemplateIndex).collect(Collectors.toList());
        Set<Integer> renderedIndexes = sections.stream().map(Section::getTemplateIndex).collect(Collectors.toSet());
        List<Integer> emptySectionIndexes = new ArrayList<>();
        for (int i = 0; i < template.getSections().size(); i++) {
            if (template.getSections().get(i).isEnabled() && !renderedIndexes.contains(i)) {
                emptySectionIndexes.add(i);
            }
        }
        return new TicketPreview(LinearTicketRenderer.title(template, finding), description, description.length(),
            fileSections, fileSectionIndexes, emptySectionIndexes, LinearTicketRenderer.DETAILS_FILE_NAME,
            finding.getTestInfo().getName(), finding.getSeverity().name(), resultHexId);
    }

    private TestingRunResult resolvePreviewResult(String findingRef) throws Exception {
        String ref = StringUtils.trimToEmpty(findingRef);
        if (ref.contains("result=")) {
            ref = StringUtils.substringBefore(StringUtils.substringBefore(
                StringUtils.substringAfter(ref, "result="), "&"), "#");
        }

        if (ref.isEmpty()) {
            List<TestingRunIssues> latest = TestingRunIssuesDao.instance.findAll(
                Filters.eq(TestingRunIssues.TEST_RUN_ISSUES_STATUS, GlobalEnums.TestRunIssueStatus.OPEN.name()),
                0, 1, Sorts.descending(TestingRunIssues.LAST_SEEN));
            if (latest.isEmpty()) {
                throw new Exception("No open issues to preview with. Paste an Akto issue link instead.");
            }
            TestingIssuesId latestId = latest.get(0).getId();
            Bson byIssue = Filters.and(
                Filters.eq(TestingRunResult.TEST_SUB_TYPE, latestId.getTestSubCategory()),
                Filters.eq(TestingRunResult.API_INFO_KEY, latestId.getApiInfoKey()));
            TestingRunResult result = TestingRunResultDao.instance.findOne(byIssue);
            if (result == null) {
                result = VulnerableTestingRunResultDao.instance.findOne(byIssue);
            }
            if (result == null) {
                throw new Exception("Could not find the test result of the latest issue. Paste an Akto issue link instead.");
            }
            return result;
        }

        if (!ObjectId.isValid(ref)) {
            throw new Exception("Paste an Akto issue link, for example .../dashboard/issues?result=<id>.");
        }
        Bson byId = Filters.eq(Constants.ID, new ObjectId(ref));
        TestingRunResult result = TestingRunResultDao.instance.findOne(byId);
        if (result == null) {
            result = VulnerableTestingRunResultDao.instance.findOne(byId);
        }
        if (result == null) {
            throw new Exception("No test result found for " + ref + ".");
        }
        return result;
    }

    @Getter
    @AllArgsConstructor
    public static class TicketPreview {
        private final String title;
        private final String description;
        private final int descriptionLength;
        private final List<String> fileSections;
        private final List<Integer> fileSectionIndexes;
        private final List<Integer> emptySectionIndexes;
        private final String fileName;
        private final String findingName;
        private final String severity;
        private final String testingRunResultHexId;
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
