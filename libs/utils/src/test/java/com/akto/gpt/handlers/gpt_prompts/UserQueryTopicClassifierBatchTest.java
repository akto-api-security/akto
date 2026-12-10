package com.akto.gpt.handlers.gpt_prompts;

import com.mongodb.BasicDBObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedList;
import java.util.List;
import java.util.Queue;

import static org.junit.Assert.*;

/** handleBatch result alignment: the model sometimes returns fewer results than queries. */
public class UserQueryTopicClassifierBatchTest {

    /** Serves scripted responses to call() in order; a null entry makes the call throw. */
    private static class Scripted extends UserQueryTopicClassifier {
        final Queue<String> responses;
        int calls = 0;
        Scripted(String... responses) { this.responses = new LinkedList<>(Arrays.asList(responses)); }
        @Override protected String call(String prompt) throws Exception {
            calls++;
            String r = responses.poll();
            if (r == null) throw new RuntimeException("boom");
            return r;
        }
    }

    private static String item(Integer index, String summary) {
        return "{" + (index != null ? "\"index\":" + index + "," : "")
            + "\"domain\":\"technology\",\"subDomain\":\"frontend\",\"harmful\":false,\"summary\":\"" + summary + "\"}";
    }

    private static String results(String... items) { return "{\"results\":[" + String.join(",", items) + "]}"; }

    private static List<BasicDBObject> inputs(int n) {
        List<BasicDBObject> in = new ArrayList<>();
        for (int i = 0; i < n; i++) in.add(new BasicDBObject(UserQueryTopicClassifier.QUERY_PAYLOAD, "q" + i));
        return in;
    }

    @Test
    public void oneDroppedOfTen_keepsTheNineByIndex_andRetriesOnlyTheMissingOne() {
        String[] items = new String[9];
        int k = 0;
        for (int i = 1; i <= 10; i++) if (i != 4) items[k++] = item(i, "s" + i);
        Scripted c = new Scripted(results(items), results(item(1, "retried")));

        List<BasicDBObject> out = c.handleBatch(inputs(10));

        assertEquals(2, c.calls); // one batch call + one individual call, not 11
        assertEquals(10, out.size());
        assertEquals("retried", out.get(3).getString("summary"));
        assertEquals("s5", out.get(4).getString("summary"));   // not shifted onto position 4
        assertEquals("s10", out.get(9).getString("summary"));
    }

    @Test
    public void halfOrMoreMissing_fallsBackToIndividualCalls() {
        String[] items = new String[5];
        for (int i = 0; i < 5; i++) items[i] = item(i + 1, "s");
        String single = results(item(1, "solo"));
        Scripted c = new Scripted(results(items), single, single, single, single, single, single, single, single, single, single);

        List<BasicDBObject> out = c.handleBatch(inputs(10));

        assertEquals(11, c.calls);
        assertEquals(10, out.size());
        assertEquals("solo", out.get(7).getString("summary"));
    }

    @Test
    public void justUnderHalfMissing_retriesOnlyTheMissing() {
        String[] items = new String[6];
        for (int i = 0; i < 6; i++) items[i] = item(i + 1, "s");
        String single = results(item(1, "retried"));
        Scripted c = new Scripted(results(items), single, single, single, single);
        List<BasicDBObject> out = c.handleBatch(inputs(10)); // 4 missing -> 40%
        assertEquals(5, c.calls); // batch + the 4 missing only
        assertEquals("s", out.get(5).getString("summary"));
        assertEquals("retried", out.get(6).getString("summary"));
        assertEquals("retried", out.get(9).getString("summary"));
    }

    @Test
    public void resultsWithoutIndex_areUsedPositionallyOnlyWhenCountIsExact() {
        Scripted exact = new Scripted(results(item(null, "a"), item(null, "b")));
        List<BasicDBObject> out = exact.handleBatch(inputs(2));
        assertEquals(1, exact.calls);
        assertEquals("b", out.get(1).getString("summary"));

        // 3 of 4 with no index: positions are unknowable, so nothing from the batch is trusted.
        String single = results(item(1, "solo"));
        Scripted short3 = new Scripted(results(item(null, "a"), item(null, "b"), item(null, "c")), single, single, single, single);
        out = short3.handleBatch(inputs(4));
        assertEquals(5, short3.calls);
        assertEquals("solo", out.get(0).getString("summary"));
    }

    @Test
    public void duplicateOrOutOfRangeIndex_isNotTrusted() {
        String single = results(item(1, "solo"));
        Scripted c = new Scripted(results(item(1, "a"), item(1, "b"), item(3, "c")), single, single, single);
        List<BasicDBObject> out = c.handleBatch(inputs(3)); // count is exact, so positional use is allowed
        assertEquals(1, c.calls);
        assertEquals("b", out.get(1).getString("summary"));

        Scripted oob = new Scripted(results(item(1, "a"), item(9, "b")), single, single, single);
        out = oob.handleBatch(inputs(4)); // 2 of 4, bad index -> all missing -> fallback
        assertEquals(5, oob.calls);
    }

    @Test
    public void aMissingRecordWhoseRetryAlsoFails_staysNull() {
        String[] items = new String[3];
        for (int i = 0; i < 3; i++) items[i] = item(i + 1, "s");
        Scripted c = new Scripted(results(items)); // 4th input missing; retry call throws
        List<BasicDBObject> out = c.handleBatch(inputs(4));
        assertEquals(2, c.calls);
        assertNull(out.get(3));
        assertEquals("s", out.get(2).getString("summary"));
    }

    @Test
    public void batchCallFailure_fallsBackAndAFailingRecordStaysNull() {
        String single = results(item(1, "solo"));
        Scripted c = new Scripted((String) null, single, null);
        List<BasicDBObject> out = c.handleBatch(inputs(2));
        assertEquals(3, c.calls);
        assertEquals("solo", out.get(0).getString("summary"));
        assertNull(out.get(1));
    }
}
