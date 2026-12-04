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
    public static final String APP_ALERTS = "appAlerts";
    public static final String UPDATED_TS = "updatedTs";

    // The open alert of one vulnerable app on the device.
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AppAlert {
        private String appKey; // "name#version"
        private String hash; // of the CVEs the alert last reported
        private String endpoint; // the alert's endpoint, which with the actor and host is what identifies it
    }

    private String id; // the device id, so one document per device
    private String hash; // before alerts were per app: of the vulnerable apps and CVEs last reported
    private boolean vulnerable; // true while an open alert exists for the device
    private String actor;
    private String host;
    private String endpoint; // before alerts were per app: the device's one event
    private List<String> appNames; // before alerts were per app: the apps that event was raised for
    private List<AppAlert> appAlerts; // one open alert per vulnerable app; null on a document saved before alerts were per app
    private int updatedTs;
}
