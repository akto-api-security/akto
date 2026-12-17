package com.akto.filter;

import com.akto.dao.context.Context;
import com.akto.service.TimedService;
import com.opensymphony.xwork2.ActionContext;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class InfraMetricsFilterTest {
    private HttpServletRequest request;
    private HttpServletResponse response;

    @Before
    public void setup() {
        request = mock(HttpServletRequest.class);
        response = mock(HttpServletResponse.class);
        Map<String, Object> attributes = new HashMap<>();
        when(request.getAttribute(anyString())).thenAnswer(i -> attributes.get(i.getArgument(0)));
        doAnswer(i -> attributes.put(i.getArgument(0), i.getArgument(1)))
                .when(request).setAttribute(anyString(), any());
        when(request.getRequestURI()).thenReturn("/api/fetchActiveTestRunsStatus");
        when(response.getStatus()).thenReturn(200);
        ActionContext.of().withServletRequest(request).bind();
        Context.accountId.set(42);
    }

    @After
    public void cleanup() {
        ActionContext.clear();
        Context.accountId.remove();
    }

    @Test
    public void logsOnlySlowPollsAndCountsRowsWithoutValues() {
        List<String> rows = Arrays.asList("secret", "value");
        assertSame(rows, TimedService.requestStep("runningSummaries", () -> rows));
        assertNull(InfraMetricsFilter.slowRequestLog(request, response, 999, true));
        String message = InfraMetricsFilter.slowRequestLog(request, response, 1000, true);
        assertTrue(message.contains("route=/api/fetchActiveTestRunsStatus accountId=42 status=200 durationMs=1000"));
        assertTrue(message.contains("runningSummariesMs="));
        assertTrue(message.contains("runningSummariesRows=2"));
        assertFalse(message.contains("secret"));
        assertEquals("", TimedService.requestSteps(mock(HttpServletRequest.class)));
    }

    @Test
    public void keepsTheOriginalExceptionAndRedactsUnknownPaths() {
        when(request.getRequestURI()).thenReturn("/api/session/private-token?key=secret");
        IOException failure = new IOException("private-message");
        try {
            TimedService.requestStep("threatHeaders", () -> { throw failure; });
            fail();
        } catch (IOException e) {
            assertSame(failure, e);
        }
        String message = InfraMetricsFilter.slowRequestLog(request, response, 2000, false);
        assertTrue(message.contains("status=unhandled"));
        assertTrue(message.contains("failedStep=threatHeaders"));
        assertFalse(message.contains("private"));
        assertFalse(message.contains("secret"));
    }

    @Test
    public void worksOutsideStrutsAndWithBrokenAttributes() {
        when(request.getAttribute(anyString())).thenThrow(new IllegalStateException());
        assertEquals("ok", TimedService.requestStep("sample", () -> "ok"));
        ActionContext.clear();
        assertEquals("ok", TimedService.requestStep("sample", () -> "ok"));
    }
}
