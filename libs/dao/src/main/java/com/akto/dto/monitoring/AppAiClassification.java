package com.akto.dto.monitoring;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A name added to, or taken off, the default AI app list; shared by every account. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class AppAiClassification {

    public static final String AI = "ai";

    private String id; // the normalized app name
    private boolean ai;
    private String source; // who listed it, e.g. "manual"
    private int checkedAt;
}
