package com.akto.testing.smart_testing;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.bson.types.ObjectId;

import com.akto.dto.testing.SmartAgentConfig;
import com.akto.dto.testing.TestingRun;

/**
 * One run's smart testing settings, fixed when the run starts. A test sees them only when it belongs to that run's
 * summary (bound to the test's thread by TestExecutor.runTestNew), so a test left over from an earlier run - maybe
 * another account's - never gets this run's models, agent or prompt, and never turns smart testing on by itself.
 */
public final class SmartTestingRun {

    public static final SmartTestingRun OFF = new SmartTestingRun(null, false, null, null, null, null, null);
    // ops kill switch: smart testing stays off for every run, whatever the run asks for
    static boolean disabled = "true".equalsIgnoreCase(System.getenv("SMART_TESTING_DISABLED"));
    private static final ThreadLocal<SmartTestingRun> CURRENT = ThreadLocal.withInitial(() -> OFF);

    private final ObjectId summaryId;
    private final boolean on;
    private final String customPrompt;
    private final SmartAgentConfig smartAgent;
    private final List<Map<String, Object>> agentModels;
    private final String note;
    private final String skipReason;
    private final AtomicLong tests = new AtomicLong();
    private final AtomicLong vulnerable = new AtomicLong();
    private final AtomicLong skipped = new AtomicLong();
    private final AtomicLong verifications = new AtomicLong();

    public SmartTestingRun(ObjectId summaryId, boolean on, String customPrompt, SmartAgentConfig smartAgent,
                           List<Map<String, Object>> agentModels, String note, String skipReason) {
        this.summaryId = summaryId;
        this.on = on;
        this.customPrompt = customPrompt;
        this.smartAgent = smartAgent;
        this.agentModels = agentModels;
        this.note = note;
        this.skipReason = skipReason;
    }

    /** True when the run asks for smart testing and it isn't switched off for this module. */
    public static boolean wanted(TestingRun testingRun) {
        return !disabled && testingRun != null && testingRun.getRunAutomatedTests();
    }

    /** These settings for a test of the given summary; OFF for a test of any other run. */
    public SmartTestingRun forSummary(ObjectId testSummaryId) {
        return summaryId != null && summaryId.equals(testSummaryId) ? this : OFF;
    }

    public static SmartTestingRun current() {
        return CURRENT.get();
    }

    public static void bind(SmartTestingRun run) {
        CURRENT.set(run != null ? run : OFF);
    }

    public static void unbind() {
        CURRENT.remove();
    }

    public void countTest(boolean wasVulnerable, boolean wasSkipped) {
        tests.incrementAndGet();
        if (wasVulnerable) vulnerable.incrementAndGet();
        if (wasSkipped) skipped.incrementAndGet();
    }

    public void countVerification() {
        verifications.incrementAndGet();
    }

    /** One line for the run's log: how its smart testing went. */
    public String summary() {
        return tests.get() + " smart test(s): " + vulnerable.get() + " vulnerable, " + skipped.get()
                + " skipped; " + verifications.get() + " template finding(s) verified by smart testing";
    }

    public ObjectId getSummaryId() {
        return summaryId;
    }

    public boolean isOn() {
        return on;
    }

    public String getCustomPrompt() {
        return customPrompt;
    }

    public SmartAgentConfig getSmartAgent() {
        return smartAgent;
    }

    public List<Map<String, Object>> getAgentModels() {
        return agentModels;
    }

    /** Shown on each smart test's steps (e.g. agent files that could not be read). */
    public String getNote() {
        return note;
    }

    /** Non-null when this run's smart tests can't be run (no model, models unreadable, engine down): they are skipped with it. */
    public String getSkipReason() {
        return skipReason;
    }
}
