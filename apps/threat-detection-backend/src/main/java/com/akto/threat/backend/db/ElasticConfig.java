package com.akto.threat.backend.db;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class ElasticConfig extends SiemConfig {
    private String url;
    private String apiKey;
    private String dataStream; // blank or absent means the default stream
}
