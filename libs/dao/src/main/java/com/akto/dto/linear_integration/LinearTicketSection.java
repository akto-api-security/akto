package com.akto.dto.linear_integration;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class LinearTicketSection {

    public enum Type {
        SUMMARY,
        AKTO_LINK,
        DESCRIPTION,
        IMPACT,
        REMEDIATION,
        TAGS,
        CWE,
        CVE,
        REFERENCES,
        REQUEST_RESPONSE,
        ATTACK_CONVERSATION,
        VALIDATION_REASON,
        FINDING_REMEDIATION,
        TEST_RUN_DETAILS,
        CUSTOM
    }

    private Type type;
    private boolean enabled;
    private String heading;
    private String body;

    public LinearTicketSection(Type type, boolean enabled) {
        this(type, enabled, null, null);
    }
}
