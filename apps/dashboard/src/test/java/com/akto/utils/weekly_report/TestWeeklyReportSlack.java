package com.akto.utils.weekly_report;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.junit.Test;

import com.akto.utils.weekly_report.WeeklyReportSlack.Outcome;
import com.akto.utils.weekly_report.WeeklyReportSlack.Run;

public class TestWeeklyReportSlack {

    private static final ZoneId PACIFIC = ZoneId.of("US/Pacific");
    // Monday Dec 7, 2026, 8 AM Pacific
    private static final int NEXT_MONDAY = (int) ZonedDateTime.of(2026, 12, 7, 8, 0, 0, 0, PACIFIC).toEpochSecond();

    private static Run run() {
        return new Run(WeeklyReportCategory.AGENTIC, 1782927559).account("Demo Corp", PACIFIC)
                .week(LocalDate.of(2026, 11, 23)).attempt(1, 3);
    }

    @Test
    public void aSentReportNamesTheAccountWeekAndEveryAdmin() {
        Run run = run();
        run.sent("a@demo.com");
        run.sent("b@demo.com");
        String text = WeeklyReportSlack.message(run, Outcome.SENT, null, NEXT_MONDAY);
        assertTrue(text.startsWith(":white_check_mark: *Akto Argus weekly report SENT*"));
        assertTrue(text.contains("*Account:* Demo Corp (1782927559)"));
        assertTrue(text.contains("*Week:* Nov 23 – Nov 29, 2026  ·  *Attempt:* 1/3"));
        assertTrue(text.contains("*Sent to (2):* a@demo.com, b@demo.com"));
        assertTrue(text.contains("*Next report:* Mon Dec 7, 08:00 US/Pacific"));
        assertFalse(text.contains("Not sent"));
    }

    @Test
    public void aPartialReportListsWhoDidNotGetItAndWhy() {
        Run run = run();
        run.sent("a@demo.com");
        run.failed("b@demo.com", "SendGrid did not accept the email, status 403 sender not verified");
        String text = WeeklyReportSlack.message(run, Outcome.PARTIAL, null, NEXT_MONDAY);
        assertTrue(text.startsWith(":warning: *Akto Argus weekly report PARTIAL*"));
        assertTrue(text.contains("*Sent to (1):* a@demo.com"));
        assertTrue(text.contains("*Not sent to (1):*\n• b@demo.com: SendGrid did not accept the email, status 403 sender not verified"));
    }

    @Test
    public void aFailedAttemptSaysWhenItIsRetried() {
        Run run = run().attempt(2, 3);
        run.failed("a@demo.com", "PDF timed out");
        int retryAt = NEXT_MONDAY + 30 * 60;
        String text = WeeklyReportSlack.message(run, Outcome.RETRYING, "PDF timed out", retryAt);
        assertTrue(text.startsWith(":x: *Akto Argus weekly report FAILED, will retry*"));
        assertTrue(text.contains("*Attempt:* 2/3"));
        assertTrue(text.contains("*Sent to (0):* nobody"));
        assertTrue(text.contains("*Next attempt:* Mon Dec 7, 08:30 US/Pacific"));
    }

    @Test
    public void aSkippedReportGivesTheReason() {
        String text = WeeklyReportSlack.message(run(), Outcome.SKIPPED, "No admins to send the report to", NEXT_MONDAY);
        assertTrue(text.startsWith(":fast_forward: *Akto Argus weekly report SKIPPED*"));
        assertTrue(text.contains("*Reason:* No admins to send the report to"));
        assertFalse(text.contains("Attempt"));
        assertFalse(text.contains("Sent to"));
    }

    @Test
    public void longErrorsAreCutAndSlackMarkupIsEscaped() {
        Run run = new Run(WeeklyReportCategory.AGENTIC, 1).account("<Acme> & Co", PACIFIC);
        StringBuilder longError = new StringBuilder();
        for (int i = 0; i < 100; i++) longError.append("error\n");
        String text = WeeklyReportSlack.message(run, Outcome.FAILED, longError.toString(), 0);
        assertTrue(text.contains("&lt;Acme&gt; &amp; Co"));
        String reason = text.substring(text.indexOf("*Reason:* ") + "*Reason:* ".length());
        assertEquals(301, reason.length());
        assertTrue(reason.endsWith("…"));
        assertFalse(text.contains("Next"));
    }

    @Test
    public void aJobFailureIsReported() {
        String text = WeeklyReportSlack.jobFailed(new IllegalStateException("Mongo down"));
        assertTrue(text.contains("*Weekly report job failed*: IllegalStateException: Mongo down"));
    }

    @Test
    public void whitelistAlertsAreClearlyMarkedAndKeepLoginPrivate() {
        Run run = run().testing(true);
        run.sent("private-login");
        String text = WeeklyReportSlack.message(run, Outcome.SENT, null, NEXT_MONDAY);
        assertTrue(text.startsWith("*[TEST]*"));
        assertTrue(text.contains("1 sent, 0 failed"));
        assertFalse(text.contains("private-login"));
    }
}
