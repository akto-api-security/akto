package com.akto.wiz;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

/**
 * Tests how the url of an issue is made absolute before it is exported to Wiz.
 */
public class TestWizIssueUrlResolution {

    @Test
    public void testRelativeUrlWithHost() throws Exception {
        assertEquals("https://api.example.com/orders", WizIntegrationUtils.resolveIssueUrl("/orders", "api.example.com"));
    }

    @Test
    public void testAbsoluteUrlIsReturnedAsIs() throws Exception {
        assertEquals("https://api.example.com/x", WizIntegrationUtils.resolveIssueUrl("https://api.example.com/x", "other.com"));
        assertEquals("http://api.example.com/x", WizIntegrationUtils.resolveIssueUrl("http://api.example.com/x", null));
    }

    // The scheme is matched case-insensitively and as "scheme://", not as a prefix of the path
    @Test
    public void testSchemeCheckIsNotAPrefixMatch() throws Exception {
        assertEquals("HTTPS://api.example.com/x", WizIntegrationUtils.resolveIssueUrl("HTTPS://api.example.com/x", "h.com"));
        assertEquals("https://h.com/httpstatus/200", WizIntegrationUtils.resolveIssueUrl("httpstatus/200", "h.com"));
    }

    @Test
    public void testHostWithPort() throws Exception {
        assertEquals("https://10.0.0.5:8080/x", WizIntegrationUtils.resolveIssueUrl("/x", "10.0.0.5:8080"));
    }

    // The scheme of a bare host is assumed: https, except an explicit :80 which is taken as http
    @Test
    public void testHostWithPort80IsHttp() throws Exception {
        assertEquals("http://api.example.com:80/x", WizIntegrationUtils.resolveIssueUrl("/x", "api.example.com:80"));
        assertEquals("https://api.example.com:8080/x", WizIntegrationUtils.resolveIssueUrl("/x", "api.example.com:8080"));
        assertEquals("https://api.example.com:443/x", WizIntegrationUtils.resolveIssueUrl("/x", "api.example.com:443"));
    }

    // A host that merely starts with "http" is still a bare host
    @Test
    public void testHostStartingWithHttp() throws Exception {
        assertEquals("https://httpbin.org/health", WizIntegrationUtils.resolveIssueUrl("/health", "httpbin.org"));
    }

    @Test
    public void testHostWithScheme() throws Exception {
        assertEquals("https://api.example.com/health", WizIntegrationUtils.resolveIssueUrl("/health", "https://api.example.com"));
        assertEquals("http://api.example.com/health", WizIntegrationUtils.resolveIssueUrl("/health", "HTTP://api.example.com/"));
    }

    @Test
    public void testNoHost() throws Exception {
        for (String host : new String[]{null, "", "   "}) {
            try {
                WizIntegrationUtils.resolveIssueUrl("/x", host);
                fail("expected IllegalStateException for host: " + host);
            } catch (IllegalStateException expected) {
                assertEquals("Host name not found", expected.getMessage());
            }
        }
    }
}
