package com.akto.action.guardrail;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class TurnTrackerTest {

    @Test
    public void replyLandsInThePromptTurnThatProducedIt() {
        String firstPrompt = TurnTracker.turnId("s1", 1);
        String replyToFirst = TurnTracker.turnId("s1", 1);
        assertEquals(firstPrompt, replyToFirst);
        assertNotEquals(firstPrompt, TurnTracker.turnId("s1", 3));
        assertNotEquals(firstPrompt, TurnTracker.turnId("s2", 1));
    }

    @Test
    public void toolCallsJoinTheLatestPromptTurnOfTheirSession() {
        TurnTracker tracker = new TurnTracker();
        assertNull(tracker.currentTurn("s1"));
        tracker.startTurn("s1", "turn_a");
        tracker.startTurn("s2", "turn_x");
        tracker.startTurn("s1", "turn_b");
        assertEquals("turn_b", tracker.currentTurn("s1"));
        assertEquals("turn_x", tracker.currentTurn("s2"));
    }

    @Test
    public void aReplyIsRecordedOncePerTurn() {
        TurnTracker tracker = new TurnTracker();
        assertTrue(tracker.firstReply("s1", "turn_a"));
        assertFalse(tracker.firstReply("s1", "turn_a"));
        assertTrue(tracker.firstReply("s1", "turn_b"));
        assertTrue(tracker.firstReply("s2", "turn_a"));
    }
}
