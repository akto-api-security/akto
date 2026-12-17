package com.akto.filter;

import com.akto.dao.context.Context;
import com.akto.listener.InfraMetricsListener;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.metrics.MetricLabelBuilder;
import com.akto.service.TimedService;

import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Timer;

import javax.servlet.*;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

public class InfraMetricsFilter implements Filter {

    private static final LoggerMaker loggerMaker = new LoggerMaker(InfraMetricsFilter.class, LogDb.DASHBOARD);

    static String slowRequestLog(HttpServletRequest request, HttpServletResponse response, long durationMs, boolean completed) {
        if (durationMs < 1000) return null;
        String route = MetricLabelBuilder.templatize(request.getRequestURI());
        // Never include query parameters, path credentials or arbitrary user input.
        if (route == null || !route.matches("/api/[a-zA-Z][a-zA-Z0-9_-]{0,100}/?")) route = "/api/other";
        return "SlowDashboardApi route=" + route + " accountId=" + Context.accountId.get()
                + " status=" + (completed || response.isCommitted() ? response.getStatus() : "unhandled")
                + " durationMs=" + durationMs + TimedService.requestSteps(request);
    }

    @Override
    public void init(FilterConfig filterConfig) { }

    @Override
    public void destroy() {

    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain filterChain) throws IOException, ServletException {
        long start = System.nanoTime();
        boolean completed = false;
        long duration;
        try {
            filterChain.doFilter(request, response);
            completed = true;
        } finally {
            duration = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            try {
                String message = slowRequestLog((HttpServletRequest) request, (HttpServletResponse) response, duration, completed);
                if (message != null) loggerMaker.warn(message);
            } catch (RuntimeException ignored) {
                // Diagnostics must not mask failures from the request chain.
            }
        }

        try {
            HttpServletResponse httpServletResponse = (HttpServletResponse) response;
            HttpServletRequest  httpServletRequest = (HttpServletRequest) request;

            int statusCode = httpServletResponse.getStatus();
            // templatize the path so ids do not explode metric cardinality
            String uri = MetricLabelBuilder.templatize(httpServletRequest.getRequestURI());
            String method = httpServletRequest.getMethod();

            // Account id is set by UserDetailsFilter, which wraps this filter in the chain,
            // so the ThreadLocal is still populated here (metric is recorded before the
            // outer filter's finally clears it). Fall back to "unknown" for unauthenticated
            // requests so the label stays present and bounded.
            Integer accountIdValue = Context.accountId.get();
            String accountId = accountIdValue == null ? "unknown" : accountIdValue.toString();

            // OpenTelemetry HTTP server semantic-convention label names. The Prometheus
            // registry renders the dotted keys as underscores (http_route, etc.).
            ArrayList<Tag> tags = new ArrayList<>(Arrays.asList(
                    // templatized route, not the raw path, to keep cardinality bounded
                    Tag.of("http.route", uri),
                    Tag.of("http.request.method", method),
                    // real HTTP status code (bounded set) instead of a good/bad collapse
                    Tag.of("http.response.status_code", Integer.toString(statusCode)),
                    // tenant dimension; cardinality scales with active account count
                    Tag.of("account.id", accountId)
            ));

            // Single histogram named per the OTel/Micrometer convention. Micrometer
            // appends the base unit, publishing http_server_request_duration_seconds with
            // _count (request total), _sum and _bucket{le=...} series; Prometheus derives
            // request rates and quantiles from these, so no separate request counter and
            // no client-side percentiles are needed.
            Timer.builder("http.server.request.duration")
                    .description("HTTP server request duration")
                    .tags(tags)
                    // Prometheus adds the +Inf bucket automatically.
                    .serviceLevelObjectives(
                            Duration.ofMillis(100), Duration.ofMillis(300), Duration.ofMillis(600),
                            Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ofSeconds(5),
                            Duration.ofSeconds(10), Duration.ofSeconds(15), Duration.ofSeconds(30),
                            Duration.ofSeconds(60), Duration.ofSeconds(90))
                    .register(InfraMetricsListener.registry)
                    .record(duration, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, String.format("Inframetrics filter Error: %s", e.toString()), LogDb.DASHBOARD);
        }

    }

}
