package com.akto.dto.agentic_sessions;

import com.akto.DaoInit;
import org.bson.BsonDateTime;
import org.bson.BsonDocument;
import org.bson.BsonDocumentReader;
import org.bson.BsonDocumentWriter;
import org.bson.codecs.Codec;
import org.bson.codecs.DecoderContext;
import org.bson.codecs.EncoderContext;
import org.bson.codecs.configuration.CodecRegistry;
import org.junit.Test;

import java.util.Arrays;
import java.util.Date;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class TestTraceSummaryCodec {

    private static final CodecRegistry REGISTRY = DaoInit.createCodecRegistry();

    private static <T> BsonDocument encode(Class<T> clazz, T value) {
        BsonDocument doc = new BsonDocument();
        REGISTRY.get(clazz).encode(new BsonDocumentWriter(doc), value, EncoderContext.builder().build());
        return doc;
    }

    private static <T> T decode(Class<T> clazz, BsonDocument doc) {
        Codec<T> codec = REGISTRY.get(clazz);
        return codec.decode(new BsonDocumentReader(doc), DecoderContext.builder().build());
    }

    @Test
    public void userAnalysisDataWrittenByAnOlderBuildDecodesWithEmptyRefs() {
        BsonDocument old = BsonDocument.parse(
            "{\"userName\":\"a@b.c\",\"aiSummary\":\"s\",\"totalInputTokens\":{\"$numberLong\":\"5\"},\"lastUpdatedAt\":{\"$numberLong\":\"9\"}}");
        UserAnalysisData data = decode(UserAnalysisData.class, old);
        assertEquals("s", data.getAiSummary());
        assertNotNull(data.getSummaryRefs());
        assertTrue(data.getSummaryRefs().isEmpty());
        assertEquals(0L, data.getSummaryUpdatedAt());
    }

    @Test
    public void unknownFieldsAreIgnoredOnDecode() {
        // What an older build does when it reads a document carrying fields it has never heard of.
        BsonDocument withFuture = BsonDocument.parse(
            "{\"userName\":\"a@b.c\",\"aiSummary\":\"s\",\"someFutureField\":{\"x\":1},"
            + "\"summaryRefs\":[{\"traceId\":\"t1\",\"unknownRefField\":true}]}");
        UserAnalysisData data = decode(UserAnalysisData.class, withFuture);
        assertEquals("a@b.c", data.getUserName());
        assertEquals("t1", data.getSummaryRefs().get(0).getTraceId());
    }

    @Test
    public void summaryRefsRoundTrip() {
        UserAnalysisData data = new UserAnalysisData();
        data.setUserName("a@b.c");
        data.setSummaryRefs(Arrays.asList(new UserAnalysisData.SummaryRef("t1", "s1", 100L, "Title", "Sum")));
        data.setSummaryUpdatedAt(200L);
        UserAnalysisData back = decode(UserAnalysisData.class, encode(UserAnalysisData.class, data));
        assertEquals(1, back.getSummaryRefs().size());
        assertEquals("s1", back.getSummaryRefs().get(0).getSessionIdentifier());
        assertEquals(100L, back.getSummaryRefs().get(0).getTimestampMs());
        assertEquals(200L, back.getSummaryUpdatedAt());
    }

    @Test
    public void traceSummaryRoundTripKeepsExpiresAtAsABsonDate() {
        TraceSummary ts = new TraceSummary();
        ts.setId("trace-1");
        ts.setUserNameLower("a@b.c");
        ts.setAtlasTraffic(true);
        ts.setLatestTs(1_700_000_000_000L);
        ts.setExpiresAt(new Date(1_707_776_000_000L));
        ts.setTopics(Arrays.asList(new TraceSummary.Topic("technology", "backend")));

        BsonDocument doc = encode(TraceSummary.class, ts);
        // The TTL index only fires on a BSON Date, never on a long epoch.
        assertTrue(doc.get(TraceSummary.EXPIRES_AT) instanceof BsonDateTime);
        assertTrue(doc.getBoolean(TraceSummary.ATLAS_TRAFFIC).getValue());

        TraceSummary back = decode(TraceSummary.class, doc);
        assertEquals("trace-1", back.getId());
        assertTrue(back.isAtlasTraffic());
        assertEquals(1, back.getTopics().size());
        assertEquals("backend", back.getTopics().get(0).getSubTopic());
        assertEquals(1_707_776_000_000L, back.getExpiresAt().getTime());
    }

    @Test
    public void guardrailFieldsRoundTripAndAnOlderDocumentReadsAsNotFlagged() {
        TraceSummary ts = new TraceSummary();
        ts.setId("t1");
        ts.setGuardrailViolated(true);
        ts.setGuardrailPolicies(Arrays.asList("A", "B"));
        BsonDocument doc = encode(TraceSummary.class, ts);
        assertTrue(doc.getBoolean(TraceSummary.GUARDRAIL_VIOLATED).getValue());
        TraceSummary back = decode(TraceSummary.class, doc);
        assertTrue(back.isGuardrailViolated());
        assertEquals(Arrays.asList("A", "B"), back.getGuardrailPolicies());

        doc.remove(TraceSummary.GUARDRAIL_VIOLATED);
        doc.remove(TraceSummary.GUARDRAIL_POLICIES);
        TraceSummary old = decode(TraceSummary.class, doc);
        assertFalse(old.isGuardrailViolated());
        assertTrue(old.getGuardrailPolicies().isEmpty());
    }
}
