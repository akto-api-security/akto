package com.akto.tracing.datadog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Turns the text Datadog stores for a span's input or output into the chat shape Argus renders: a
 * {@code messages} array of {@code {role, content}} objects. Datadog keeps it as a JSON string, either a list of
 * messages, an object wrapping the list under "messages" (LangChain writes the messages as [role, text] pairs), or
 * free text. Anything that is not message-shaped becomes one user message holding the text unchanged, so no text is
 * ever dropped or rewritten.
 */
final class DatadogMessages {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ObjectReader LENIENT = JSON.reader().with(JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS);
    /** Fields of a structured input that hold the text a person wrote, most specific first. */
    private static final String[] TEXT_FIELDS = {"UserQuery", "input_text", "MessageContent", "body_text", "body",
            "content", "order_prompt_data.content", "prompt_data.content", "email_convos.email_content", "email_chain", "email"};
    private static final Pattern CONTEXT_LINE = Pattern.compile("(?i)current (date|time|date ?time)\\s*:[^\n]*");
    private static final List<String> CHAT_ROLES = Arrays.asList("system", "user", "assistant", "tool", "function", "developer");
    private static final List<String> FIELDS_WITH_SUBJECT = Arrays.asList("body", "body_text", "email_convos.email_content");

    private DatadogMessages() {}

    /**
     * The request messages for an input text. A text that is not a message list is one user message. When the message
     * Argus shows (the last user one) is a structured record, its readable field becomes the content and the record
     * stays under "raw".
     */
    static ArrayNode requestMessages(String text) {
        List<ObjectNode> parsed = messages(text);
        ArrayNode out = JSON.createArrayNode();
        if (parsed == null) {
            ObjectNode only = out.addObject();
            String readable = readable(text);
            // A cut-off message list keeps its first content only; whose it was is not known.
            boolean cutList = readable != null && text.trim().startsWith("[{\"content\"") && !parses(text);
            only.put("role", cutList ? "unknown" : "user").put("content", readable == null ? text : readable);
            if (readable != null) only.put("raw", text);
            return out;
        }
        parsed.forEach(out::add);
        ObjectNode shown = parsed.get(parsed.size() - 1);
        for (ObjectNode message : parsed) {
            if ("user".equals(message.path("role").asText())) shown = message;
        }
        String content = shown.path("content").isTextual() ? shown.path("content").asText() : "";
        String readable = readable(content);
        if (readable != null) shown.put("content", readable).put("raw", content);
        return out;
    }

    /**
     * The prompt to show when the last user message is not one: agents often send the instruction first and then the
     * data or a context line as further user messages. Null when the last user message already is the prompt, or no
     * user message reads as one. The messages themselves are never reordered or relabelled.
     */
    static String displayPrompt(ArrayNode messages) {
        String last = null;
        String prose = null;
        for (JsonNode message : messages) {
            if (!"user".equals(message.path("role").asText()) || !message.path("content").isTextual()) continue;
            last = message.path("content").asText();
            if (isProse(last)) prose = last;
        }
        return last == null || isProse(last) ? null : prose;
    }

    private static boolean isProse(String content) {
        String text = content.trim();
        if (text.isEmpty() || text.startsWith("{") || text.startsWith("[") || CONTEXT_LINE.matcher(text).matches()) {
            return false;
        }
        return Arrays.stream(text.split("\n")).anyMatch(line -> !line.trim().isEmpty() && !line.trim().startsWith("#"));
    }

    /** The readable field of a structured record, or null when the text is not one or has no such field. */
    static String readable(String text) {
        String trimmed = text == null ? "" : text.trim();
        if (!(trimmed.startsWith("[") || trimmed.startsWith("{"))) {
            return null;
        }
        JsonNode root;
        try {
            root = LENIENT.readTree(trimmed);
        } catch (Exception e) {
            return salvage(trimmed);
        }
        if (root.isArray()) root = root.path(0);
        for (String field : TEXT_FIELDS) {
            JsonNode owner = root;
            JsonNode value = root;
            for (String part : field.split("\\.")) {
                if (value.isArray()) value = value.path(0);
                owner = value;
                value = value.path(part);
            }
            if (value.isTextual() && !value.asText().trim().isEmpty()) {
                String subject = FIELDS_WITH_SUBJECT.contains(field) ? owner.path("subject").asText("").trim() : "";
                return subject.isEmpty() ? value.asText() : subject + "\n\n" + value.asText();
            }
        }
        return null;
    }

    private static boolean parses(String text) {
        try {
            LENIENT.readTree(text.trim());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** For a record that is not valid JSON (cut off at the size limit, or bad escapes): the first readable string field. */
    private static String salvage(String text) {
        for (String field : TEXT_FIELDS) {
            String key = field.substring(field.lastIndexOf('.') + 1);
            String raw = firstStringValue(text, key);
            if (raw == null) continue;
            String value = unescape(raw);
            if (!value.trim().isEmpty()) return value;
        }
        return null;
    }

    /**
     * The still-escaped text of the first "key": "..." string, up to its closing quote or the end of the text.
     * Scanned by hand: a regex for this recurses once per character and overflows the stack on a long value.
     */
    private static String firstStringValue(String text, String key) {
        String quoted = "\"" + key + "\"";
        for (int at = text.indexOf(quoted); at >= 0; at = text.indexOf(quoted, at + 1)) {
            int i = skipSpaces(text, at + quoted.length());
            if (i >= text.length() || text.charAt(i) != ':') continue;
            i = skipSpaces(text, i + 1);
            if (i >= text.length() || text.charAt(i) != '"') continue;
            int start = i + 1;
            int end = start;
            while (end < text.length() && text.charAt(end) != '"') {
                end += text.charAt(end) == '\\' ? 2 : 1;
            }
            return text.substring(start, Math.min(end, text.length()));
        }
        return null;
    }

    private static int skipSpaces(String text, int from) {
        int i = from;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) i++;
        return i;
    }

    private static String unescape(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < raw.length()) {
                char next = raw.charAt(++i);
                if (next == 'n') out.append('\n');
                else if (next == 't') out.append('\t');
                else if (next == 'r') out.append('\r');
                else if (next == '"' || next == '\\' || next == '/') out.append(next);
                else out.append(c).append(next);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /** The reply text of an output text: the assistant messages joined, or the text itself when it is not a message list. */
    static String responseText(String text) {
        List<ObjectNode> parsed = messages(text);
        if (parsed == null) {
            return text;
        }
        List<String> assistant = new ArrayList<>();
        List<String> any = new ArrayList<>();
        for (ObjectNode message : parsed) {
            String content = contentText(message.path("content"));
            if (content.isEmpty()) continue;
            any.add(content);
            if ("assistant".equals(message.path("role").asText())) assistant.add(content);
        }
        List<String> chosen = assistant.isEmpty() ? any : assistant;
        return chosen.isEmpty() ? text : String.join("\n", chosen);
    }

    /** The messages in the text, or null when it is not a non-empty list of message-shaped items. */
    private static List<ObjectNode> messages(String text) {
        String trimmed = text == null ? "" : text.trim();
        if (!(trimmed.startsWith("[") || trimmed.startsWith("{"))) {
            return null;
        }
        JsonNode root;
        try {
            root = JSON.readTree(trimmed);
        } catch (Exception e) {
            return null;
        }
        JsonNode list = root.isArray() ? root : root.path("messages");
        if (!list.isArray() || list.size() == 0) {
            return null;
        }
        List<ObjectNode> out = new ArrayList<>();
        boolean anyContent = false;
        for (JsonNode item : list) {
            ObjectNode message = message(item);
            if (message == null) {
                return null;
            }
            anyContent |= item.isArray() || item.has("content");
            out.add(message);
        }
        return anyContent ? out : null;
    }

    /**
     * One message, with every field kept. A turn that only calls a tool has a role and no content; anything else
     * without content is not a chat message.
     */
    private static ObjectNode message(JsonNode item) {
        if (item.isObject() && item.path("role").isTextual()) {
            String role = role(item.path("role").asText());
            if (!item.has("content") && !CHAT_ROLES.contains(role)) return null;
            ObjectNode out = ((ObjectNode) item).deepCopy();
            out.put("role", role);
            if (item.path("content").isMissingNode() || item.path("content").isNull()) out.put("content", "");
            return out;
        }
        if (item.isArray() && item.size() == 2 && item.get(0).isTextual() && item.get(1).isTextual()) {
            return JSON.createObjectNode().put("role", role(item.get(0).asText())).put("content", item.get(1).asText());
        }
        return null;
    }

    private static String role(String raw) {
        switch (raw.trim().toLowerCase()) {
            case "human": return "user";
            case "ai": return "assistant";
            default: return raw.trim().toLowerCase();
        }
    }

    private static String contentText(JsonNode content) {
        if (content.isTextual()) return content.asText().trim();
        if (content.isNull() || content.isMissingNode()) return "";
        return content.toString();
    }
}
