package com.akto.mcp;

import com.akto.dto.OriginalHttpResponse;
import com.akto.util.HttpRequestResponseUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.Request;
import okhttp3.Response;
import okio.Buffer;
import okio.BufferedSource;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/** Reads one JSON-RPC reply from a Streamable HTTP POST response. */
public final class JsonRpcSseResponse {
    public static final String DEFAULT_ACCEPT = "application/json, text/event-stream";
    public static final String MINI_TESTING_HEADER = "x-akto-agent-import-sse";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final JsonNode requestId;

    private JsonRpcSseResponse(JsonNode requestId) {
        this.requestId = requestId;
    }

    public static JsonRpcSseResponse forPost(String method, String body) {
        JsonNode id = "POST".equalsIgnoreCase(method) ? requestId(body) : null;
        return id == null ? null : new JsonRpcSseResponse(id);
    }

    public void configure(Request.Builder builder, String accept) {
        builder.tag(JsonRpcSseResponse.class, this);
        if (StringUtils.isBlank(accept)) {
            builder.header(HttpRequestResponseUtils.HEADER_ACCEPT, DEFAULT_ACCEPT);
        }
    }

    public static OriginalHttpResponse readIfStreamed(Request request, Response response,
            Map<String, List<String>> headers, int maxBytes) {
        JsonRpcSseResponse reader = request.tag(JsonRpcSseResponse.class);
        if (reader == null || !response.isSuccessful() || !StringUtils.containsIgnoreCase(
                response.header(HttpRequestResponseUtils.CONTENT_TYPE), HttpRequestResponseUtils.TEXT_EVENT_STREAM_CONTENT_TYPE)) {
            return null;
        }
        if (response.body() == null) {
            throw new StreamReadException("The event stream had no response body");
        }

        try {
            JsonNode result = reader.read(response.body().source(), maxBytes);
            headers.keySet().removeIf(name -> "Content-Length".equalsIgnoreCase(name)
                || "Content-Encoding".equalsIgnoreCase(name) || "Transfer-Encoding".equalsIgnoreCase(name));
            // Keep the SSE format so callers can use their existing response handling.
            return new OriginalHttpResponse("data: " + result + "\n\n", headers, response.code());
        } catch (IOException e) {
            throw new StreamReadException("Could not read a matching JSON-RPC response from the event stream", e);
        }
    }

    public static JsonNode findBufferedReply(JsonNode requestId, String body) {
        Buffer source = new Buffer().writeUtf8(StringUtils.defaultString(body));
        try {
            return new JsonRpcSseResponse(requestId).read(source, source.size() + 1);
        } catch (IOException | StreamReadException e) {
            return null;
        }
    }

    public static boolean hasSuccessfulReply(String requestBody, String responseBody, String contentType) {
        JsonNode requestId = requestId(requestBody);
        if (requestId == null) {
            return false;
        }
        JsonNode reply = StringUtils.containsIgnoreCase(contentType, HttpRequestResponseUtils.TEXT_EVENT_STREAM_CONTENT_TYPE)
            ? findBufferedReply(requestId, responseBody) : matchingResponse(requestId, responseBody);
        return reply != null && reply.hasNonNull("result") && !reply.hasNonNull("error")
            && !reply.path("result").path("isError").booleanValue();
    }

    JsonNode read(BufferedSource source, long remaining) throws IOException {
        StringBuilder data = new StringBuilder();
        while (remaining > 0) {
            long newline = source.indexOf((byte) '\n', 0, remaining);
            long byteCount = newline >= 0 ? newline + 1 : source.buffer().size();
            if (newline < 0 && byteCount >= remaining) {
                break;
            }
            if (byteCount == 0) {
                JsonNode result = matchingResponse(requestId, data.toString());
                if (result != null) {
                    return result;
                }
                throw new StreamReadException("The event stream ended without a matching JSON-RPC response");
            }

            String line = source.readUtf8(byteCount);
            remaining -= byteCount;
            if ("\n".equals(line) || "\r\n".equals(line)) {
                JsonNode result = matchingResponse(requestId, data.toString());
                if (result != null) {
                    return result;
                }
                data.setLength(0);
            } else if (line.startsWith("data:")) {
                data.append(line.substring(5));
                if (newline < 0) {
                    data.append('\n');
                }
            }
        }
        throw new StreamReadException("The event stream exceeded the response size limit before a matching JSON-RPC response");
    }

    public static JsonNode requestId(String body) {
        JsonNode request = readJson(body);
        if (request == null || !hasJsonRpcVersion(request) || !request.path("method").isTextual()) {
            return null;
        }
        JsonNode id = request.path("id");
        return id.isTextual() || id.isNumber() ? id : null;
    }

    private static JsonNode matchingResponse(JsonNode requestId, String data) {
        JsonNode message = readJson(data);
        return message != null && hasJsonRpcVersion(message) && requestId.equals(message.get("id"))
                && !message.has("method") && (message.has("result") || message.has("error"))
            ? message : null;
    }

    private static boolean hasJsonRpcVersion(JsonNode message) {
        return McpSchema.JSONRPC_VERSION.equals(message.path("jsonrpc").textValue());
    }

    private static JsonNode readJson(String payload) {
        if (StringUtils.isBlank(payload)) {
            return null;
        }
        try {
            return MAPPER.readTree(payload);
        } catch (IOException e) {
            return null;
        }
    }

    public static final class StreamReadException extends IllegalStateException {
        private StreamReadException(String message) {
            super(message);
        }

        private StreamReadException(String message, IOException cause) {
            super(message, cause);
        }
    }
}
