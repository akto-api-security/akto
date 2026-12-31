package com.akto.threat.backend.db;

import lombok.Getter;
import lombok.Setter;

/** One account's settings for one SIEM destination, stored in common.siem_integrations. */
@Getter
@Setter
public abstract class SiemConfig {
    private String id;
    private int accountId;
    private String type;
    private boolean enabled;
}
