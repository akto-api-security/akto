package com.akto.utils.weekly_report;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.Locale;

/**
 * Time maths for the weekly report. The send day and hour, and which week is reported, follow the account's
 * timezone; the report page then counts that week Monday to Sunday in UTC.
 */
public final class WeeklyReportTimes {

    private static final DateTimeFormatter DAY_MONTH = DateTimeFormatter.ofPattern("MMM d", Locale.US);
    private static final DateTimeFormatter DAY_MONTH_YEAR = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US);
    private static final DateTimeFormatter WEEKDAY_DAY_MONTH = DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.US);
    private static final DateTimeFormatter WEEKDAY_DAY_MONTH_YEAR = DateTimeFormatter.ofPattern("EEEE, MMM d, yyyy", Locale.US);

    private WeeklyReportTimes() {}

    /** The account's timezone; accounts may hold a differently-cased or unknown id, which fall back to UTC. */
    public static ZoneId zoneOf(String timezone) {
        if (timezone == null || timezone.isEmpty()) return ZoneOffset.UTC;
        try {
            return ZoneId.of(timezone);
        } catch (Exception e) {
            for (String id : ZoneId.getAvailableZoneIds()) {
                if (id.equalsIgnoreCase(timezone)) return ZoneId.of(id);
            }
            return ZoneOffset.UTC;
        }
    }

    /** The first time strictly after {@code afterEpoch} that falls on the given ISO weekday and hour in the zone. */
    public static int nextRunAt(int dayOfWeek, int hour, ZoneId zone, int afterEpoch) {
        ZonedDateTime after = Instant.ofEpochSecond(afterEpoch).atZone(zone);
        ZonedDateTime candidate = after.with(TemporalAdjusters.nextOrSame(DayOfWeek.of(dayOfWeek)))
                .withHour(hour).withMinute(0).withSecond(0).withNano(0);
        if (!candidate.isAfter(after)) {
            candidate = candidate.plusWeeks(1);
        }
        return (int) candidate.toEpochSecond();
    }

    /**
     * Monday of the last complete week, in the account's timezone, before {@code runAtEpoch}: the week the email
     * reports on. Counting it in UTC instead would make a Monday-morning send east of UTC (still Sunday in UTC)
     * report the week before last.
     */
    public static LocalDate reportWeekStart(int runAtEpoch, ZoneId zone) {
        LocalDate runDay = Instant.ofEpochSecond(runAtEpoch).atZone(zone).toLocalDate();
        return runDay.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1);
    }

    /** "Nov 23 – Nov 29, 2026", or "Dec 28, 2026 – Jan 3, 2027" across a year end. */
    public static String shortPeriod(LocalDate weekStart) {
        return period(weekStart, DAY_MONTH, DAY_MONTH_YEAR);
    }

    /** "Monday, Nov 23 – Sunday, Nov 29, 2026". */
    public static String longPeriod(LocalDate weekStart) {
        return period(weekStart, WEEKDAY_DAY_MONTH, WEEKDAY_DAY_MONTH_YEAR);
    }

    private static String period(LocalDate weekStart, DateTimeFormatter sameYear, DateTimeFormatter withYear) {
        LocalDate weekEnd = weekStart.plusDays(6);
        DateTimeFormatter startFormat = weekStart.getYear() == weekEnd.getYear() ? sameYear : withYear;
        return weekStart.format(startFormat) + " – " + weekEnd.format(withYear);
    }
}
