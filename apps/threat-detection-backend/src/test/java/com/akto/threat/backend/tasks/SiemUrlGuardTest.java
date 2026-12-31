package com.akto.threat.backend.tasks;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;

// Literal addresses throughout, so no test depends on DNS.
class SiemUrlGuardTest {

    private final SiemUrlGuard hosted = new SiemUrlGuard(false);
    private final SiemUrlGuard selfHosted = new SiemUrlGuard(true);

    @Test
    void allowsAPublicHttpsAddress() {
        assertNull(hosted.reject("https://93.184.216.34:9200"));
        assertNull(hosted.reject("https://93.184.216.34/elastic"));
    }

    @Test
    void refusesAnythingButAPlainHttpsUrl() {
        for (String url : new String[] {null, "", "not a url", "http://93.184.216.34", "https://user:pw@93.184.216.34",
                "https://user@93.184.216.34", "https://:pw@93.184.216.34",
                "https://93.184.216.34/?a=1", "https://93.184.216.34/#x"}) {
            assertNotNull(hosted.reject(url), url);
        }
    }

    @Test
    void alwaysRefusesThisMachineLinkLocalAndMetadata() {
        for (String host : new String[] {"127.0.0.1", "0.0.0.0", "169.254.169.254", "100.100.100.200", "[::1]",
                "[fd00:ec2::254]", "[fe80::1]", "[::ffff:127.0.0.1]"}) {
            assertNotNull(selfHosted.reject("https://" + host), host);
        }
    }

    @Test
    void refusesPrivateNetworksUnlessSelfHosted() {
        for (String host : new String[] {"10.0.0.5", "172.16.0.5", "192.168.1.5", "100.64.0.1", "[fd12::1]"}) {
            assertNotNull(hosted.reject("https://" + host), host);
            assertNull(selfHosted.reject("https://" + host), host);
        }
    }

    @Test
    void checksTheTargetAgainAtConnectTimeButNotOtherNames() {
        assertThrows(UnknownHostException.class, () -> hosted.dnsFor("localhost").lookup("localhost"));
        assertDoesNotThrow(() -> hosted.dnsFor("elastic.example.com").lookup("localhost")); // e.g. a proxy
    }
}
