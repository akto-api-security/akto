package com.akto.linear;

import com.akto.dto.HttpResponseParams;
import com.akto.dto.linear_integration.LinearTicketSection;
import com.akto.dto.linear_integration.LinearTicketTemplate;
import com.akto.dto.test_editor.Info;
import com.akto.dto.testing.AgentConversationResult;
import com.akto.dto.testing.GenericTestResult;
import com.akto.dto.testing.TestResult;
import com.akto.dto.testing.TestingRunResult;
import com.akto.log.LoggerMaker;
import com.akto.util.enums.GlobalEnums.Severity;
import com.akto.utils.CurlUtils;
import com.mongodb.BasicDBObject;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.apache.commons.lang3.StringUtils;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class LinearTicketRenderer {

    private static final LoggerMaker logger = new LoggerMaker(LinearTicketRenderer.class, LoggerMaker.LogDb.DASHBOARD);

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*(\\w+)\\s*\\}\\}");
    private static final Pattern BACKTICK_RUN = Pattern.compile("`+");
    private static final String ROOT_CAUSE_MARKER = "ROOT CAUSE ANALYSIS";
    public static final String DETAILS_FILE_NAME = "akto-finding-details.md";
    private static final int FILE_STUB_RESERVE = 1000;
    private static final int DESCRIPTION_MARGIN = 1000;
    private static final DateTimeFormatter TIME_FORMAT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    @Getter
    @Builder
    public static class Finding {
        private final Info testInfo;
        private final TestingRunResult testingRunResult;
        private final Severity severity;
        private final String method;
        private final String host;
        private final String endpoint;
        private final String aktoIssueUrl;
        private final List<AgentConversationResult> conversations;
        private final String testRunName;
        private final String requestResponseMarkdown;
    }

    @Getter
    @Setter
    @AllArgsConstructor
    public static class Section {
        private final String heading;
        private final String markdown;
        private boolean core;
        private boolean asFile;
        private int templateIndex;
    }

    public static boolean needsConversations(LinearTicketTemplate template) {
        return template.getSections().stream().anyMatch(section -> section.isEnabled()
            && (section.getType() == LinearTicketSection.Type.ATTACK_CONVERSATION
                || section.getType() == LinearTicketSection.Type.VALIDATION_REASON
                || section.getType() == LinearTicketSection.Type.FINDING_REMEDIATION));
    }

    public static boolean needsTestRunName(LinearTicketTemplate template) {
        return template.getSections().stream().anyMatch(section -> section.isEnabled()
            && section.getType() == LinearTicketSection.Type.TEST_RUN_DETAILS);
    }

    public static String title(LinearTicketTemplate template, Finding finding) {
        String format = StringUtils.defaultIfBlank(template.getTitleFormat(), LinearTicketTemplate.DEFAULT_TITLE_FORMAT);
        return fill(format, finding).trim();
    }

    public static List<Section> sections(LinearTicketTemplate template, Finding finding) {
        List<Section> rendered = new ArrayList<>();
        List<LinearTicketSection> configs = template.getSections();
        for (int i = 0; i < configs.size(); i++) {
            LinearTicketSection config = configs.get(i);
            if (!config.isEnabled() || config.getType() == null) {
                continue;
            }
            Section section = render(config, finding);
            if (section != null) {
                section.setCore(LinearTicketTemplate.isDefaultSection(config.getType()));
                section.setTemplateIndex(i);
                rendered.add(section);
            }
        }
        return rendered;
    }

    public static void allocate(List<Section> sections) {
        int budget = LinearIntegrationService.MAX_DESCRIPTION_LENGTH - DESCRIPTION_MARGIN
            - FILE_STUB_RESERVE * (int) sections.stream().filter(section -> !section.isCore()).count();

        List<Section> core = new ArrayList<>();
        int coreTotal = 0;
        for (Section section : sections) {
            if (section.isCore()) {
                core.add(section);
                coreTotal += section.getMarkdown().length();
            }
        }
        if (coreTotal > budget) {
            core.sort(Comparator.comparingInt((Section section) -> section.getMarkdown().length()).reversed());
            for (Section section : core) {
                if (coreTotal <= budget) {
                    break;
                }
                section.setAsFile(true);
                coreTotal -= section.getMarkdown().length();
                budget -= FILE_STUB_RESERVE;
            }
        }

        int remaining = budget - coreTotal;
        for (Section section : sections) {
            if (section.isCore()) {
                continue;
            }
            if (section.getMarkdown().length() <= remaining) {
                remaining -= section.getMarkdown().length();
            } else {
                section.setAsFile(true);
            }
        }
    }

    public static boolean hasFileSections(List<Section> sections) {
        return sections.stream().anyMatch(Section::isAsFile);
    }

    public static String compose(List<Section> sections, String fileReference, String aktoIssueUrl) {
        StringBuilder body = new StringBuilder();
        for (Section section : sections) {
            if (!section.isAsFile()) {
                body.append(section.getMarkdown());
                continue;
            }
            body.append("## ").append(section.getHeading()).append("\n\n");
            if (fileReference != null) {
                body.append("Too long for the ticket description. Full content is in the attached file ")
                    .append(fileReference).append(".\n\n");
            } else if (aktoIssueUrl != null) {
                body.append("Too long for the ticket description. Full content is in [Akto](")
                    .append(aktoIssueUrl).append(").\n\n");
            } else {
                body.append("Too long for the ticket description. Full content is in Akto.\n\n");
            }
        }
        return LinearIntegrationService.fitToLinearLimit(body.toString());
    }

    public static String fileContent(String title, Finding finding, List<Section> sections) {
        List<Section> fileSections = new ArrayList<>();
        for (Section section : sections) {
            if (section.isAsFile()) {
                fileSections.add(section);
            }
        }

        StringBuilder content = new StringBuilder("# ").append(title).append("\n\n");
        content.append("| Field | Value |\n|---|---|\n");
        tableRow(content, "Test", finding.getTestInfo() == null ? null : finding.getTestInfo().getName());
        tableRow(content, "Severity", finding.getSeverity() == null ? null : finding.getSeverity().name());
        tableRow(content, "Endpoint", StringUtils.trimToEmpty(finding.getMethod() + " "
            + StringUtils.defaultString(finding.getHost()) + StringUtils.defaultString(finding.getEndpoint())));
        tableRow(content, "Akto issue", finding.getAktoIssueUrl() == null ? null
            : "[Open in Akto](" + finding.getAktoIssueUrl() + ")");
        tableRow(content, "Generated", TIME_FORMAT.format(Instant.now()));
        content.append("\nThese sections did not fit in the Linear ticket description, which is limited to ")
            .append(String.format("%,d", LinearIntegrationService.MAX_DESCRIPTION_LENGTH))
            .append(" characters. The rest of the finding is in the ticket.\n\n");

        content.append("## Contents\n\n");
        for (int i = 0; i < fileSections.size(); i++) {
            content.append(i + 1).append(". ").append(fileSections.get(i).getHeading()).append("\n");
        }
        content.append("\n");

        for (Section section : fileSections) {
            content.append("---\n\n").append(headed(section));
        }
        return content.toString();
    }

    private static void tableRow(StringBuilder content, String field, String value) {
        if (StringUtils.isNotBlank(value)) {
            content.append("| ").append(field).append(" | ").append(value.replace("|", "\\|")).append(" |\n");
        }
    }

    private static String headed(Section section) {
        String markdown = StringUtils.removeStart(section.getMarkdown(), "---\n\n");
        return markdown.startsWith("## ") ? markdown : "## " + section.getHeading() + "\n\n" + markdown;
    }

    private static Section render(LinearTicketSection config, Finding finding) {
        Info info = finding.getTestInfo();
        switch (config.getType()) {
            case SUMMARY:
                return section("Summary", summary(finding));
            case AKTO_LINK:
                return finding.getAktoIssueUrl() == null ? null : section("Akto issue link",
                    "[Issue link - Akto Dashboard](" + finding.getAktoIssueUrl() + ")\n\n");
            case DESCRIPTION:
                return textSection("Description", info.getDescription());
            case IMPACT:
                return textSection("Impact", info.getImpact());
            case REMEDIATION:
                return textSection("Remediation", info.getRemediation());
            case TAGS:
                return listSection("Tags", info.getTags());
            case CWE:
                return listSection("CWE", info.getCwe());
            case CVE:
                return listSection("CVE", info.getCve());
            case REFERENCES:
                return listSection("References", info.getReferences());
            case REQUEST_RESPONSE: {
                String data = finding.getRequestResponseMarkdown() != null
                    ? finding.getRequestResponseMarkdown() : requestResponseData(finding.getTestingRunResult());
                return StringUtils.isBlank(data) ? null : section("Request/Response Details",
                    "---\n\n## Request/Response Details\n\n" + data);
            }
            case ATTACK_CONVERSATION:
                return attackConversation(finding.getConversations());
            case VALIDATION_REASON:
                return textSection("Why it was flagged", validationReason(finding.getConversations()));
            case FINDING_REMEDIATION:
                return textSection("Remediation for this finding", findingRemediation(finding.getConversations()));
            case TEST_RUN_DETAILS:
                return section("Test run details", testRunDetails(finding));
            case CUSTOM: {
                String heading = StringUtils.trimToEmpty(config.getHeading());
                String body = fill(StringUtils.trimToEmpty(config.getBody()), finding);
                if (heading.isEmpty() && body.isEmpty()) {
                    return null;
                }
                String shownHeading = heading.isEmpty() ? "Notes" : heading;
                return section(shownHeading, "## " + shownHeading + "\n\n" + body + "\n\n");
            }
            default:
                return null;
        }
    }

    private static Section section(String heading, String markdown) {
        return StringUtils.isBlank(markdown) ? null : new Section(heading, markdown, false, false, -1);
    }

    private static Section textSection(String heading, String text) {
        if (StringUtils.isBlank(text)) {
            return null;
        }
        return section(heading, "## " + heading + "\n\n" + text + "\n\n");
    }

    private static Section listSection(String heading, List<String> items) {
        if (items == null || items.isEmpty()) {
            return null;
        }
        StringBuilder body = new StringBuilder("## ").append(heading).append("\n\n");
        for (String item : items) {
            body.append("- ").append(item).append("\n");
        }
        return section(heading, body.append("\n").toString());
    }

    private static String summary(Finding finding) {
        StringBuilder body = new StringBuilder();
        if (StringUtils.isNotEmpty(finding.getHost())) {
            body.append("**Host:** ").append(finding.getHost()).append("\n\n");
        }
        body.append("**Endpoint:** ").append(finding.getEndpoint()).append("\n\n");
        body.append("**HTTP Method:** ").append(finding.getMethod()).append("\n\n");
        body.append("**Severity:** ").append(finding.getSeverity().name()).append("\n\n");
        return body.toString();
    }

    private static Section attackConversation(List<AgentConversationResult> conversations) {
        if (conversations == null || conversations.isEmpty()) {
            return null;
        }
        StringBuilder body = new StringBuilder("## Attack conversation\n\n");
        int turn = 1;
        for (AgentConversationResult conversation : conversations) {
            String prompt = StringUtils.firstNonBlank(conversation.getFinalSentPrompt(), conversation.getPrompt());
            String response = agentResponse(conversation.getResponse());
            if (StringUtils.isAllBlank(prompt, response)) {
                continue;
            }
            body.append("### Turn ").append(turn++).append(" · ")
                .append(conversation.isValidation() ? "Vulnerable" : "Not vulnerable").append("\n\n");
            if (StringUtils.isNotBlank(prompt)) {
                body.append("**Prompt sent by Akto**\n\n").append(fenced(prompt));
            }
            if (StringUtils.isNotBlank(response)) {
                body.append("**Agent response**\n\n").append(fenced(response));
            }
        }
        return turn == 1 ? null : section("Attack conversation", body.toString());
    }

    private static String validationReason(List<AgentConversationResult> conversations) {
        if (conversations == null) {
            return null;
        }
        Set<String> vulnerableReasons = new LinkedHashSet<>();
        Set<String> allReasons = new LinkedHashSet<>();
        for (AgentConversationResult conversation : conversations) {
            String reason = meaningful(conversation.getValidationMessage());
            if (reason == null) {
                continue;
            }
            allReasons.add(reason);
            if (conversation.isValidation()) {
                vulnerableReasons.add(reason);
            }
        }
        Set<String> reasons = vulnerableReasons.isEmpty() ? allReasons : vulnerableReasons;
        return reasons.isEmpty() ? null : String.join("\n\n", reasons);
    }

    private static String findingRemediation(List<AgentConversationResult> conversations) {
        if (conversations == null) {
            return null;
        }
        String remediation = null;
        for (AgentConversationResult conversation : conversations) {
            String stored = meaningful(remediationText(conversation.getRemediationMessage()));
            if (stored != null) {
                remediation = stored;
                continue;
            }
            String response = conversation.getResponse();
            int marker = response == null ? -1 : response.indexOf(ROOT_CAUSE_MARKER);
            if (marker >= 0) {
                remediation = response.substring(marker).trim();
            }
        }
        return remediation;
    }

    private static String remediationText(String remediationMessage) {
        if (StringUtils.isBlank(remediationMessage)) {
            return null;
        }
        String trimmed = remediationMessage.trim();
        if (trimmed.startsWith("{")) {
            try {
                Object message = BasicDBObject.parse(trimmed).get("message");
                if (message instanceof String) {
                    return (String) message;
                }
            } catch (Exception ignored) {
                return trimmed;
            }
        }
        return trimmed;
    }

    private static String agentResponse(String response) {
        if (response == null) {
            return null;
        }
        int marker = response.indexOf(ROOT_CAUSE_MARKER);
        return marker >= 0 ? response.substring(0, marker).trim() : response.trim();
    }

    private static String meaningful(String value) {
        return StringUtils.isBlank(value) || "null".equalsIgnoreCase(value.trim()) ? null : value.trim();
    }

    private static String testRunDetails(Finding finding) {
        TestingRunResult result = finding.getTestingRunResult();
        StringBuilder body = new StringBuilder();
        if (StringUtils.isNotBlank(finding.getTestRunName())) {
            body.append("**Test run:** ").append(finding.getTestRunName()).append("\n\n");
        }
        String category = category(finding);
        if (StringUtils.isNotBlank(category)) {
            body.append("**Test category:** ").append(category).append("\n\n");
        }
        if (result != null && result.getConfidencePercentage() > 0) {
            body.append("**Confidence:** ").append(result.getConfidencePercentage()).append("%\n\n");
        }
        int testedAt = result == null ? 0 : Math.max(result.getEndTimestamp(), result.getStartTimestamp());
        if (testedAt > 0) {
            body.append("**Tested at:** ").append(TIME_FORMAT.format(Instant.ofEpochSecond(testedAt))).append("\n\n");
        }
        return body.length() == 0 ? null : "## Test run details\n\n" + body;
    }

    private static String category(Finding finding) {
        Info info = finding.getTestInfo();
        if (info != null && info.getCategory() != null && StringUtils.isNotBlank(info.getCategory().getDisplayName())) {
            return info.getCategory().getDisplayName();
        }
        return finding.getTestingRunResult() == null ? null : finding.getTestingRunResult().getTestSuperType();
    }

    static String fill(String text, Finding finding) {
        Map<String, String> values = new HashMap<>();
        values.put("testName", finding.getTestInfo() == null ? null : finding.getTestInfo().getName());
        values.put("severity", finding.getSeverity() == null ? null : finding.getSeverity().name());
        values.put("method", finding.getMethod());
        values.put("endpoint", finding.getEndpoint());
        values.put("host", finding.getHost());
        values.put("aktoLink", finding.getAktoIssueUrl());
        values.put("category", category(finding));
        values.put("testRunName", finding.getTestRunName());

        Matcher matcher = PLACEHOLDER.matcher(text);
        StringBuffer filled = new StringBuffer();
        while (matcher.find()) {
            String key = matcher.group(1);
            String replacement = values.containsKey(key) ? StringUtils.defaultString(values.get(key)) : matcher.group();
            matcher.appendReplacement(filled, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(filled);
        return filled.toString();
    }

    private static String fenced(String content) {
        int longestRun = 0;
        Matcher matcher = BACKTICK_RUN.matcher(content);
        while (matcher.find()) {
            longestRun = Math.max(longestRun, matcher.group().length());
        }
        String fence = StringUtils.repeat('`', Math.max(3, longestRun + 1));
        return fence + "\n" + content + "\n" + fence + "\n\n";
    }

    private static String requestResponseData(TestingRunResult testingRunResult) {
        try {
            if (testingRunResult == null || testingRunResult.getTestResults() == null
                || testingRunResult.getTestResults().isEmpty()) {
                return "";
            }

            GenericTestResult gtr = testingRunResult.getTestResults().get(testingRunResult.getTestResults().size() - 1);
            if (!(gtr instanceof TestResult)) {
                return "";
            }

            TestResult testResult = (TestResult) gtr;
            String originalMessage = testResult.getOriginalMessage();
            String message = testResult.getMessage();

            if (StringUtils.isBlank(originalMessage) && StringUtils.isBlank(message)) {
                return "";
            }

            String origCurl = "";
            String origResponse = "";
            String testCurl = "";
            String testResponse = "";

            if (StringUtils.isNotBlank(originalMessage)) {
                origCurl = CurlUtils.getCurl(originalMessage);
                try {
                    HttpResponseParams origObj = com.akto.runtime.utils.Utils.parseKafkaMessage(originalMessage);
                    origResponse = origObj.getPayload();
                } catch (Exception e) {
                    logger.errorAndAddToDb(e, "Error in building http response params for Linear");
                }
            }

            if (StringUtils.isNotBlank(message)) {
                testCurl = CurlUtils.getCurl(message);
                BasicDBObject testRespObj = BasicDBObject.parse(message);
                BasicDBObject testPayloadObj = BasicDBObject.parse(testRespObj.getString("response"));
                testResponse = testPayloadObj.getString("body");
            }

            StringBuilder data = new StringBuilder();
            appendCodeBlock(data, "Test Curl", testCurl);
            appendCodeBlock(data, "Test API Response", testResponse);
            appendCodeBlock(data, "Original Curl", origCurl);
            appendCodeBlock(data, "Original API Response", origResponse);
            return data.toString();

        } catch (Exception e) {
            logger.errorAndAddToDb(e, "Error building request/response data: " + e.getMessage(),
                LoggerMaker.LogDb.DASHBOARD);
            return "";
        }
    }

    private static void appendCodeBlock(StringBuilder data, String heading, String content) {
        if (StringUtils.isBlank(content)) {
            return;
        }
        data.append("### ").append(heading).append("\n\n```\n").append(content).append("\n```\n\n");
    }
}
