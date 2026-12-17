package com.akto.service;

import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.opensymphony.xwork2.ActionContext;

import javax.servlet.ServletRequest;
import java.util.Collection;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

/**
 * Base of the services that run heavy computations: wrap each one in {@link #timed} and the log says
 * which step of which class took how long (and how many rows it produced), the way
 * InsightDataLoader's per step "took Nms, N rows" lines do, without every service re-writing them.
 *
 * Logs go through {@link #logger} at info level (with the account id prefix and stored like the other
 * dashboard logs), named after the extending class.
 */
public abstract class TimedService {

    private static final String STEPS = TimedService.class.getName() + ".steps";

    @FunctionalInterface
    public interface RequestStep<T, E extends Exception> {
        T run() throws E;
    }

    /** Collect only fixed labels, timings and counts. The metrics filter logs them once for slow APIs. */
    public static <T, E extends Exception> T requestStep(String label, RequestStep<T, E> work) throws E {
        ActionContext context = ActionContext.getContext();
        ServletRequest request = context == null ? null : context.getServletRequest();
        if (request == null) return work.run();

        long start = System.nanoTime();
        T result = null;
        boolean completed = false;
        try {
            result = work.run();
            completed = true;
            return result;
        } finally {
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            try {
                appendStep(request, label, elapsed, result, completed);
            } catch (RuntimeException ignored) {
                // Request diagnostics must not alter the result or obscure the original exception.
            }
        }
    }

    private static void appendStep(ServletRequest request, String label, long elapsed, Object result, boolean completed) {
        StringBuilder steps = (StringBuilder) request.getAttribute(STEPS);
        if (steps == null) {
            steps = new StringBuilder();
            request.setAttribute(STEPS, steps);
        }
        steps.append(' ').append(label).append("Ms=").append(elapsed);
        if (!completed) steps.append(" failedStep=").append(label);
        if (result instanceof Collection<?>) {
            steps.append(' ').append(label).append("Rows=").append(((Collection<?>) result).size());
        }
    }

    public static String requestSteps(ServletRequest request) {
        Object steps = request.getAttribute(STEPS);
        return steps == null ? "" : steps.toString();
    }

    protected final LoggerMaker logger = new LoggerMaker(getClass(), LogDb.DASHBOARD);

    protected <T> T timed(String label, Supplier<T> body) {
        return timed(label, body, null);
    }

    /** @param rowCount how many rows the result holds, for the log; null to leave it out */
    protected <T> T timed(String label, Supplier<T> body, ToIntFunction<T> rowCount) {
        long startMs = System.currentTimeMillis();
        T result;
        try {
            result = body.get();
        } catch (RuntimeException e) {
            logTiming(describe(label, startMs), e);
            throw e;
        }
        logTiming(describe(label, startMs) + (rowCount == null ? "" : ", " + rowCount.applyAsInt(result) + " rows"), null);
        return result;
    }

    /** Services profiling hot paths can override this to avoid extra database writes. */
    protected void logTiming(String message, RuntimeException failure) {
        if (failure == null) {
            logger.infoAndAddToDb(message);
        } else {
            logger.errorAndAddToDb(message + " and failed: " + failure.getMessage());
        }
    }

    protected void timed(String label, Runnable body) {
        timed(label, () -> {
            body.run();
            return null;
        });
    }

    private String describe(String label, long startMs) {
        return getClass().getSimpleName() + ": " + label + " took " + (System.currentTimeMillis() - startMs)
                + "ms";
    }
}
