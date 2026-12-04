package com.akto.utils.weekly_report;

import static org.junit.Assert.assertEquals;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import org.junit.Test;

public class TestWeeklyReportTimes {

    private static final ZoneId KOLKATA = ZoneId.of("Asia/Kolkata");
    private static final int MONDAY = 1;
    private static final int FRIDAY = 5;

    private static int epoch(int year, int month, int day, int hour, int minute, ZoneId zone) {
        return (int) ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toEpochSecond();
    }

    @Test
    public void nextRunIsLaterThisWeekWhenTheDayIsStillAhead() {
        // Wednesday Dec 2, 2026 10:00 IST -> Friday Dec 4, 09:00 IST
        int after = epoch(2026, 12, 2, 10, 0, KOLKATA);
        assertEquals(epoch(2026, 12, 4, 9, 0, KOLKATA), WeeklyReportTimes.nextRunAt(FRIDAY, 9, KOLKATA, after));
    }

    @Test
    public void nextRunIsNextWeekWhenTodaysHourHasPassed() {
        // Monday Nov 30, 2026 09:00 IST exactly -> the following Monday, never the same instant
        int after = epoch(2026, 11, 30, 9, 0, KOLKATA);
        assertEquals(epoch(2026, 12, 7, 9, 0, KOLKATA), WeeklyReportTimes.nextRunAt(MONDAY, 9, KOLKATA, after));
    }

    @Test
    public void nextRunIsTodayWhenTheHourIsStillAhead() {
        int after = epoch(2026, 11, 30, 8, 59, KOLKATA);
        assertEquals(epoch(2026, 11, 30, 9, 0, KOLKATA), WeeklyReportTimes.nextRunAt(MONDAY, 9, KOLKATA, after));
    }

    @Test
    public void nextRunKeepsTheLocalHourAcrossDaylightSavingChanges() {
        // US clocks change on Nov 1, 2026: 9 AM stays 9 AM local
        ZoneId pacific = ZoneId.of("America/Los_Angeles");
        int after = epoch(2026, 10, 27, 12, 0, pacific);
        assertEquals(epoch(2026, 11, 2, 9, 0, pacific), WeeklyReportTimes.nextRunAt(MONDAY, 9, pacific, after));
    }

    @Test
    public void theReportCoversTheLastCompleteWeekInTheAccountsTimezone() {
        // Sent Monday Nov 30 08:00 IST -> Mon Nov 23 .. Sun Nov 29
        assertEquals(LocalDate.of(2026, 11, 23), WeeklyReportTimes.reportWeekStart(epoch(2026, 11, 30, 8, 0, KOLKATA), KOLKATA));
        // Sent Friday Dec 4 -> still the week of Nov 23, the last one that has ended
        assertEquals(LocalDate.of(2026, 11, 23), WeeklyReportTimes.reportWeekStart(epoch(2026, 12, 4, 9, 0, KOLKATA), KOLKATA));
        // Sent Sunday Nov 29 23:59 UTC -> the week of Nov 16 (the current week has not ended)
        assertEquals(LocalDate.of(2026, 11, 16), WeeklyReportTimes.reportWeekStart(epoch(2026, 11, 29, 23, 59, ZoneOffset.UTC), ZoneOffset.UTC));
    }

    @Test
    public void mondayMorningEastOfUtcReportsTheWeekJustEnded() {
        // Monday Nov 30 08:00 in Sydney is still Sunday Nov 29 in UTC: the report is still for the week of Nov 23
        ZoneId sydney = ZoneId.of("Australia/Sydney");
        assertEquals(LocalDate.of(2026, 11, 23), WeeklyReportTimes.reportWeekStart(epoch(2026, 11, 30, 8, 0, sydney), sydney));
    }

    @Test
    public void periodsReadNaturally() {
        LocalDate week = LocalDate.of(2026, 11, 23);
        assertEquals("Nov 23 – Nov 29, 2026", WeeklyReportTimes.shortPeriod(week));
        assertEquals("Monday, Nov 23 – Sunday, Nov 29, 2026", WeeklyReportTimes.longPeriod(week));
        assertEquals("Dec 28, 2026 – Jan 3, 2027", WeeklyReportTimes.shortPeriod(LocalDate.of(2026, 12, 28)));
    }

    @Test
    public void accountTimezonesAreReadLeniently() {
        assertEquals(KOLKATA, WeeklyReportTimes.zoneOf("Asia/Kolkata"));
        assertEquals(ZoneId.of("US/Pacific"), WeeklyReportTimes.zoneOf("Us/Pacific"));
        assertEquals(ZoneOffset.UTC, WeeklyReportTimes.zoneOf("Not/AZone"));
        assertEquals(ZoneOffset.UTC, WeeklyReportTimes.zoneOf(null));
    }
}
