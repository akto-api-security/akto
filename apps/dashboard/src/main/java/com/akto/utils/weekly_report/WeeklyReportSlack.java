package com.akto.utils.weekly_report;

import com.akto.dao.ConfigsDao;
import com.akto.dto.Config;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.util.Constants;
import com.mongodb.client.model.Filters;
import org.apache.commons.lang3.StringUtils;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Posts every weekly report run to Akto's Slack: the account, the admins who got the report, the ones who
 * did not and why, and when it runs next. The webhook is the SLACK_ALERT_WEEKLY_REPORT document in
 * common.configs, read on every message, so a new URL works without a restart. No document or no URL: no
 * messages. A Slack failure is only logged; it never affects the emails.
 */
public class WeeklyReportSlack {

    private static final LoggerMaker logger = new LoggerMaker(WeeklyReportSlack.class, LogDb.DASHBOARD);
    private static final int MAX_ERROR_LENGTH = 300;
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("EEE MMM d, HH:mm", Locale.US);

    public enum Outcome {
        SENT(":white_check_mark:", "SENT"),
        PARTIAL(":warning:", "PARTIAL"),
        RETRYING(":x:", "FAILED, will retry"),
        FAILED(":x:", "FAILED, gave up until next week"),
        SKIPPED(":fast_forward:", "SKIPPED");

        final String emoji;
        final String label;

        Outcome(String emoji, String label) {
            this.emoji = emoji;
            this.label = label;
        }
    }

    /** One run of one account's report, filled in as it goes. */
    public static class Run {
        final WeeklyReportCategory category;
        final int accountId;
        String accountName;
        ZoneId zone = ZoneId.of("UTC");
        LocalDate weekStart;
        boolean testing;
        int attempt = 1;
        int maxAttempts = 1;
        final List<String> sentTo = new ArrayList<>();
        final Map<String, String> failed = new LinkedHashMap<>();

        public Run(WeeklyReportCategory category, int accountId) {
            this.category = category;
            this.accountId = accountId;
        }

        public Run account(String name, ZoneId zone) {
            this.accountName = name;
            if (zone != null) this.zone = zone;
            return this;
        }

        public Run week(LocalDate weekStart) {
            this.weekStart = weekStart;
            return this;
        }

        public LocalDate weekStart() {
            return weekStart;
        }

        public Run testing(boolean testing) {
            this.testing = testing;
            return this;
        }

        public Run attempt(int attempt, int maxAttempts) {
            this.attempt = attempt;
            this.maxAttempts = maxAttempts;
            return this;
        }

        public void sent(String email) {
            sentTo.add(email);
        }

        public void failed(String email, String reason) {
            failed.put(email, reason);
        }
    }

    /**
     * The message for a finished run. reason: why it was skipped, or failed before any email (null otherwise).
     * nextAt: the next attempt (RETRYING) or next week's run (epoch seconds, 0 = unknown).
     */
    static String message(Run run, Outcome outcome, String reason, int nextAt) {
        String product = run.category == null ? "Weekly" : run.category.getProductName();
        StringBuilder text = new StringBuilder();
        if (run.testing) text.append("*[TEST]* ");
        text.append(outcome.emoji).append(" *").append(escape(product)).append(" weekly report ").append(outcome.label).append("*\n");
        text.append("*Account:* ").append(escape(StringUtils.defaultIfBlank(run.accountName, "unknown")))
                .append(" (").append(run.accountId).append(")\n");
        if (run.weekStart != null) {
            text.append("*Week:* ").append(WeeklyReportTimes.shortPeriod(run.weekStart));
            if (outcome != Outcome.SKIPPED) text.append("  ·  *Attempt:* ").append(run.attempt).append("/").append(run.maxAttempts);
            text.append("\n");
        }
        if (run.testing) {
            text.append("*Recipients:* ").append(run.sentTo.size()).append(" sent, ").append(run.failed.size()).append(" failed\n");
        } else if (!run.sentTo.isEmpty() || !run.failed.isEmpty()) {
            text.append("*Sent to (").append(run.sentTo.size()).append("):* ")
                    .append(run.sentTo.isEmpty() ? "nobody" : escape(String.join(", ", run.sentTo))).append("\n");
        }
        if (!run.testing && !run.failed.isEmpty()) {
            text.append("*Not sent to (").append(run.failed.size()).append("):*\n");
            for (Map.Entry<String, String> entry : run.failed.entrySet()) {
                text.append("• ").append(escape(entry.getKey())).append(": ").append(escape(shorten(entry.getValue()))).append("\n");
            }
        }
        if (reason != null && (run.testing || run.failed.isEmpty())) {
            text.append("*Reason:* ").append(escape(shorten(reason))).append("\n");
        }
        if (nextAt > 0) {
            text.append(outcome == Outcome.RETRYING ? "*Next attempt:* " : "*Next report:* ")
                    .append(WHEN.format(Instant.ofEpochSecond(nextAt).atZone(run.zone))).append(" ").append(run.zone.getId()).append("\n");
        }
        return text.toString().trim();
    }

    /** The job itself failed, not one account. */
    static String jobFailed(Throwable e) {
        return ":rotating_light: *Weekly report job failed*: " + escape(shorten(e.getClass().getSimpleName() + ": " + e.getMessage()))
                + "\nNext scheduler check in 15 minutes. Claimed deliveries have their own retry time.";
    }

    public static void post(Run run, Outcome outcome, String reason, int nextAt) {
        post(message(run, outcome, reason, nextAt));
    }

    public static void postJobFailed(String stage, Throwable e) {
        post(":rotating_light: *Weekly report job failed* · " + stage + " · " + e.getClass().getSimpleName()
                + "\nNext scheduler check in 15 minutes. Claimed deliveries have their own retry time.");
    }

    public static void postJobFailed(Throwable e) {
        post(jobFailed(e));
    }

    private static void post(String message) {
        try {
            String url = webhookUrl();
            if (url != null) LoggerMaker.sendToSlack(url, message);
        } catch (Exception e) {
            logger.error("Could not post the weekly report to Slack: " + e.getMessage());
        }
    }

    private static String webhookUrl() {
        Config config = ConfigsDao.instance.findOne(Filters.eq(Constants.ID, Config.SlackAlertWeeklyReportConfig.CONFIG_ID));
        if (!(config instanceof Config.SlackAlertWeeklyReportConfig)) return null;
        return StringUtils.trimToNull(((Config.SlackAlertWeeklyReportConfig) config).getSlackWebhookUrl());
    }

    static String shorten(String text) {
        if (text == null) return "unknown error";
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= MAX_ERROR_LENGTH ? oneLine : oneLine.substring(0, MAX_ERROR_LENGTH) + "…";
    }

    // Slack mrkdwn: these three must be escaped, everything else is shown as is
    static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
