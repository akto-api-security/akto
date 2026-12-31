package com.akto.threat.backend.db;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class QRadarConfig extends SiemConfig {
    private String url;
    private String authToken;
}
