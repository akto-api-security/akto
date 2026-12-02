package com.akto.dto.monitoring;

import java.util.List;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class EndpointVulnState {

    public static final String HASH = "hash";
    public static final String VULNERABLE = "vulnerable";
    public static final String ACTOR = "actor";
    public static final String HOST = "host";
    public static final String ENDPOINT = "endpoint";
    public static final String APP_NAMES = "appNames";
    public static final String UPDATED_TS = "updatedTs";

    private String id; // the device id, so one document per device
    private String hash; // of the vulnerable apps and CVEs last reported
    private boolean vulnerable; // true while an open event exists for the device
    private String actor;
    private String host;
    private String endpoint;
    private List<String> appNames; // the apps the open event was raised for
    private int updatedTs;
}
