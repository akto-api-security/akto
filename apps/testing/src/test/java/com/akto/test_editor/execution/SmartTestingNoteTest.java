package com.akto.test_editor.execution;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.util.Collections;
import java.util.List;

import org.junit.After;
import org.junit.Test;

import com.akto.dto.testing.AiSummaryEntry;
import com.akto.testing.kafka_utils.TestingConfigurations;

/** The run's smart testing note (e.g. agent files that could not be read) is the first step of each smart test. */
public class SmartTestingNoteTest {

    @After
    public void reset() {
        TestingConfigurations.getInstance().setSmartTesting(null);
    }

    @Test
    public void aSmartTestStartsWithTheNote() {
        TestingConfigurations.getInstance().setSmartTestingNote("files could not be read");
        List<AiSummaryEntry> traces = Collections.singletonList(new AiSummaryEntry("plan", 1, "Read another user's object"));
        List<AiSummaryEntry> out = Executor.withSmartTestingNote(traces, true);
        assertEquals(2, out.size());
        assertEquals("observation", out.get(0).getPhase());
        assertEquals("files could not be read", out.get(0).getContent());
        assertEquals("plan", out.get(1).getPhase());
    }

    @Test
    public void aSmartTestWithoutStepsStillShowsTheNote() {
        TestingConfigurations.getInstance().setSmartTestingNote("files could not be read");
        assertEquals(1, Executor.withSmartTestingNote(null, true).size());
    }

    @Test
    public void normalTestsAndRunsWithoutANoteAreUnchanged() {
        List<AiSummaryEntry> traces = Collections.singletonList(new AiSummaryEntry("plan", 1, "x"));
        assertSame(traces, Executor.withSmartTestingNote(traces, true));
        TestingConfigurations.getInstance().setSmartTestingNote("files could not be read");
        assertSame(traces, Executor.withSmartTestingNote(traces, false));
        assertNull(Executor.withSmartTestingNote(null, false));
    }
}
