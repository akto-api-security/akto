package com.akto.test_editor.execution;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.util.Collections;
import java.util.List;

import org.junit.Test;

import com.akto.dto.testing.AiSummaryEntry;

/** The run's smart testing note (e.g. agent files that could not be read) is the first step of each smart test. */
public class SmartTestingNoteTest {

    @Test
    public void aSmartTestStartsWithTheNote() {
        List<AiSummaryEntry> traces = Collections.singletonList(new AiSummaryEntry("plan", 1, "Read another user's object"));
        List<AiSummaryEntry> out = Executor.withSmartTestingNote(traces, "files could not be read", true);
        assertEquals(2, out.size());
        assertEquals("observation", out.get(0).getPhase());
        assertEquals("files could not be read", out.get(0).getContent());
        assertEquals("plan", out.get(1).getPhase());
    }

    @Test
    public void aSmartTestWithoutStepsStillShowsTheNote() {
        assertEquals(1, Executor.withSmartTestingNote(null, "files could not be read", true).size());
    }

    @Test
    public void normalTestsAndRunsWithoutANoteAreUnchanged() {
        List<AiSummaryEntry> traces = Collections.singletonList(new AiSummaryEntry("plan", 1, "x"));
        assertSame(traces, Executor.withSmartTestingNote(traces, null, true));
        assertSame(traces, Executor.withSmartTestingNote(traces, "files could not be read", false));
        assertNull(Executor.withSmartTestingNote(null, "files could not be read", false));
    }
}
