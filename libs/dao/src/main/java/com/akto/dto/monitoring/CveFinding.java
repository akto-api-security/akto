package com.akto.dto.monitoring;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** One CVE or advisory found for an installed app version, with the severity its source rated it. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class CveFinding {

    private String id;
    private String severity; // CRITICAL, HIGH, MEDIUM, LOW, or UNKNOWN when the source gave no rating
    private double score; // CVSS base score, 0 when unknown
}
