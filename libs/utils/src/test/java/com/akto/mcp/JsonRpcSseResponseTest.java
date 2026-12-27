package com.akto.mcp;

import okhttp3.Request;
import okio.Buffer;
import okio.Okio;
import okio.Source;
import okio.Timeout;
import org.junit.Test;

import static org.junit.Assert.*;

public class JsonRpcSseResponseTest {
    private static final String REQUEST = "{\"jsonrpc\":\"2.0\",\"method\":\"tools/call\",\"id\":2}";

    @Test
    public void stopsReadingAfterMatchingResponseWithoutWaitingForEof() throws Exception {
        Buffer events = new Buffer().writeUtf8(
            "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\r\n\r\n"
            + "data: {\"jsonrpc\":\"2.0\",\"id\":\"2\",\"result\":{}}\n\n"
            + "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":2,\n"
            + "data: \"result\":{\"answer\":\"hello\"}}\n\n");
        Source openStream = new Source() {
            @Override
            public long read(Buffer sink, long byteCount) {
                if (events.size() == 0) {
                    throw new AssertionError("The reader waited for the stream to close");
                }
                return events.read(sink, Math.min(byteCount, 12));
            }

            @Override
            public Timeout timeout() {
                return Timeout.NONE;
            }

            @Override
            public void close() {
            }
        };

        JsonRpcSseResponse reader = JsonRpcSseResponse.forPost("POST", REQUEST);
        assertEquals("hello", reader.read(Okio.buffer(openStream), 4096).path("result").path("answer").asText());
    }

    @Test
    public void returnsMatchingErrorsAndRejectsMissingAndOversizedResults() throws Exception {
        JsonRpcSseResponse reader = JsonRpcSseResponse.forPost("POST", REQUEST);
        String error = "data: {\"jsonrpc\":\"2.0\",\"id\":2,\"error\":{\"code\":-32603}}\n\n";
        assertEquals(-32603, reader.read(new Buffer().writeUtf8(error), 4096).path("error").path("code").asInt());
        assertThrows(JsonRpcSseResponse.StreamReadException.class,
            () -> reader.read(new Buffer().writeUtf8(error.replace("\"id\":2", "\"id\":3")), 4096));
        assertThrows(JsonRpcSseResponse.StreamReadException.class, () -> reader.read(new Buffer().writeUtf8(error), 20));
    }

    @Test
    public void defaultsAcceptOnlyForJsonRpcPosts() {
        assertNull(JsonRpcSseResponse.forPost("GET", REQUEST));
        assertNull(JsonRpcSseResponse.forPost("POST", "{\"prompt\":\"hello\"}"));

        JsonRpcSseResponse reader = JsonRpcSseResponse.forPost("POST", REQUEST);
        Request.Builder request = new Request.Builder().url("https://example.com/mcp");
        reader.configure(request, null);
        assertEquals(JsonRpcSseResponse.DEFAULT_ACCEPT, request.build().header("Accept"));
        reader.configure(request.header("Accept", "application/json"), "application/json");
        assertEquals("application/json", request.build().header("Accept"));
    }
}
