package com.akto.dto.linear_integration;

import com.akto.dto.linear_integration.LinearTicketSection.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class LinearTicketTemplate {

    public static final String DEFAULT_TITLE_FORMAT = "Akto Report - {{testName}} ({{method}} - {{endpoint}})";

    private static final List<Type> DEFAULT_ENABLED = Arrays.asList(Type.SUMMARY, Type.AKTO_LINK,
        Type.DESCRIPTION, Type.IMPACT, Type.REMEDIATION, Type.TAGS, Type.CWE, Type.CVE, Type.REFERENCES,
        Type.REQUEST_RESPONSE);
    private static final List<Type> DEFAULT_DISABLED = Arrays.asList(Type.ATTACK_CONVERSATION,
        Type.VALIDATION_REASON, Type.FINDING_REMEDIATION, Type.TEST_RUN_DETAILS);

    private static final List<Type> AGENTIC_ORDER = Arrays.asList(Type.SUMMARY, Type.AKTO_LINK,
        Type.DESCRIPTION, Type.IMPACT, Type.VALIDATION_REASON, Type.ATTACK_CONVERSATION, Type.REMEDIATION,
        Type.FINDING_REMEDIATION, Type.REQUEST_RESPONSE, Type.TAGS, Type.CWE, Type.CVE, Type.REFERENCES,
        Type.TEST_RUN_DETAILS);

    private String titleFormat = DEFAULT_TITLE_FORMAT;
    private List<LinearTicketSection> sections = new ArrayList<>();

    public static LinearTicketTemplate defaultTemplate() {
        List<LinearTicketSection> sections = new ArrayList<>();
        DEFAULT_ENABLED.forEach(type -> sections.add(new LinearTicketSection(type, true)));
        DEFAULT_DISABLED.forEach(type -> sections.add(new LinearTicketSection(type, false)));
        return new LinearTicketTemplate(DEFAULT_TITLE_FORMAT, sections);
    }

    public static LinearTicketTemplate agenticTemplate() {
        List<LinearTicketSection> sections = new ArrayList<>();
        AGENTIC_ORDER.forEach(type -> sections.add(new LinearTicketSection(type, true)));
        return new LinearTicketTemplate(DEFAULT_TITLE_FORMAT, sections);
    }

    public static boolean isDefaultSection(Type type) {
        return DEFAULT_ENABLED.contains(type);
    }
}
