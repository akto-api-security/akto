package com.akto.action;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.time.LocalDate;

import org.junit.Before;
import org.junit.Test;

import com.akto.dao.context.Context;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;

public class TestWeeklyReportAction {

    @Before
    public void setup() {
        Context.accountId.set(1_000_000);
        Context.contextSource.set(CONTEXT_SOURCE.AGENTIC);
    }

    @Test
    public void onlyRandomJobIdsCanBePolled() {
        WeeklyReportAction action = new WeeklyReportAction();
        action.setJobId("6b114715e0db086fdf163754");   // an ObjectId: guessable, not one we hand out
        assertEquals("ERROR", action.downloadWeeklyReportPdf());
        assertNull(action.getPdf());
    }

    @Test
    public void onlyLastWeekCanBeDownloaded() {
        // Friday Dec 4, 2026 10:00 UTC -> Mon Nov 23 .. Sun Nov 29
        assertEquals(LocalDate.of(2026, 11, 23), WeeklyReportAction.lastWeek(1796378400));
        // Monday Nov 30, 00:00 UTC -> the week that ended a second ago
        int mondayMidnight = 1795996800;
        assertEquals(LocalDate.of(2026, 11, 23), WeeklyReportAction.lastWeek(mondayMidnight));
        // Sunday Nov 29, 23:59:59 UTC -> that week has not ended yet, so the one before
        assertEquals(LocalDate.of(2026, 11, 16), WeeklyReportAction.lastWeek(mondayMidnight - 1));
    }

    @Test
    public void dashboardsWithoutAWeeklyReportAreRefused() {
        Context.contextSource.set(CONTEXT_SOURCE.API);
        WeeklyReportAction action = new WeeklyReportAction();
        assertEquals("ERROR", action.downloadWeeklyReportPdf());
    }
}
