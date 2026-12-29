package com.akto.action.guardrail;

import com.akto.utils.HarnessContext;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ProviderAdapter for Anthropic Claude inference hooks. Parses the "prompt frame"
 * (transcript in messages[], plus request_id / session_id / model / metadata) and
 * renders Anthropic's verdict {@code {"action":"allow"|"deny","deny_reason","reference_id"}}.
 */
public class ClaudeAdapter implements ProviderAdapter {

    private static final ObjectMapper objectMapper = new ObjectMapper();
    private static final String PROMPT = "prompt";
    private static final String TOOL_CALL = "tool_call";
    private static final String USER = "user";
    private static final String ASSISTANT = "assistant";
    private static final int DENY_REASON_MAX = 500;
    private static final int REFERENCE_ID_MAX = 50;

    @Override
    public String name() {
        return "claude";
    }

    @Override
    @SuppressWarnings("unchecked")
    public ParsedRequest parse(Map<String, Object> body) {
        ParsedRequest frame = new ParsedRequest();
        if (body == null) {
            frame.allowShortCircuit = true;
            return frame;
        }

        // "prompt" and "tool_call" are defined; any other (future) event type still needs a verdict, so allow it.
        String type = stringOrEmpty(body.get("type"));
        boolean toolCall = TOOL_CALL.equals(type);
        if (!type.isEmpty() && !PROMPT.equals(type) && !toolCall) {
            frame.allowShortCircuit = true;
            return frame;
        }
        frame.eventType = toolCall ? TOOL_CALL : PROMPT;

        frame.requestId = stringOrNull(body.get("request_id"));
        frame.sessionId = stringOrNull(body.get("session_id"));
        frame.tenantId = stringOrNull(body.get("tenant_id"));
        frame.model = stringOrNull(body.get("model"));
        if (body.get("actor") instanceof Map) {
            frame.actor = (Map<String, Object>) body.get("actor");
        }
        // source.application is an open string (claude-code = CLI, claude-ai =
        // app, config-test = connection test). Carry any value through as-is;
        // never reject an unrecognized one.
        if (body.get("source") instanceof Map) {
            frame.application = stringOrNull(((Map<String, Object>) body.get("source")).get("application"));
        }
        if (body.get("metadata") instanceof Map) {
            frame.metadata = (Map<String, Object>) body.get("metadata");
        }
        Object messages = body.get("messages");
        if (!(messages instanceof List)) {
            frame.prompt = "";
            return frame;
        }
        List<Object> msgs = (List<Object>) messages;
        if (toolCall) {
            if (msgs.isEmpty()) {
                frame.prompt = "";
                return frame;
            }
            frame.userTurns = countUserTurns(msgs);
            frame.turnKey = turnKey(msgs);
            msgs = msgs.subList(msgs.size() - 1, msgs.size());
            List<ParsedRequest.ToolCall> calls = collectToolCalls(msgs);
            frame.toolCalls = calls.isEmpty() ? null : calls;
        }
        frame.prompt = flatten(msgs);
        if (!toolCall) {
            splitAtLastResponse(frame, msgs);
            buildStep(frame, msgs);
        }
        return frame;
    }

    /**
     * Claude resends the whole conversation on every prompt event, and the earlier
     * turns got their verdict when they were new. Only the messages after the last
     * assistant turn (the new user message, plus any tool results it carries) still
     * need one; the whole transcript is judged when there is no assistant turn or
     * nothing follows it. That assistant turn is the model's response to the previous
     * prompt, which Anthropic never sends on its own, so it is carried as lastResponse
     * to be judged once, here.
     *
     * Harness context in text blocks (HarnessContext) is left out of the judged text;
     * verdictPrompt stays null when the judged text is the transcript as ingested.
     */
    private void splitAtLastResponse(ParsedRequest frame, List<Object> msgs) {
        List<Object> judged = msgs;
        for (int i = msgs.size() - 1; i >= 0; i--) {
            if (isAssistant(msgs.get(i))) {
                String response = flatten(msgs.subList(i, i + 1));
                frame.lastResponse = response.isEmpty() ? null : response;
                if (i + 1 < msgs.size()) {
                    judged = msgs.subList(i + 1, msgs.size());
                }
                break;
            }
        }
        String verdict = flatten(judged, true);
        frame.verdictPrompt = verdict.equals(frame.prompt) ? null : verdict;
    }

    private void buildStep(ParsedRequest frame, List<Object> msgs) {
        frame.userTurns = countUserTurns(msgs);
        frame.turnKey = turnKey(msgs);
        int end = msgs.size() - 1;
        while (end >= 0 && !isAssistant(msgs.get(end))) {
            end--;
        }
        List<Object> after = msgs.subList(end + 1, msgs.size());
        frame.input = side(USER, after, null);
        if (end < 0) {
            return;
        }
        int start = end;
        while (start > 0 && isAssistant(msgs.get(start - 1))) {
            start--;
        }
        int inputStart = start;
        while (inputStart > 0 && !isAssistant(msgs.get(inputStart - 1))) {
            inputStart--;
        }
        List<Object> reply = msgs.subList(start, end + 1);
        ParsedRequest.Step step = new ParsedRequest.Step();
        step.turn = countUserTurns(msgs.subList(0, start));
        step.turnKey = turnKey(msgs.subList(0, start));
        step.request = side(USER, msgs.subList(inputStart, start), null);
        step.response = side(ASSISTANT, reply, frame.model);
        step.toolCalls = collectToolCalls(reply);
        Map<String, Map<String, Object>> results = toolResults(after);
        for (ParsedRequest.ToolCall call : step.toolCalls) {
            Map<String, Object> result = call.id == null ? null : results.get(call.id);
            if (result != null) {
                call.answered = true;
                call.result = resultText(result.get("content"));
                call.resultError = Boolean.TRUE.equals(result.get("is_error"));
            }
        }
        frame.step = step;
    }

    @SuppressWarnings("unchecked")
    private static boolean isAssistant(Object msg) {
        return msg instanceof Map && ASSISTANT.equals(stringOrEmpty(((Map<String, Object>) msg).get("role")));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> toolResults(List<Object> msgs) {
        Map<String, Map<String, Object>> out = new HashMap<>();
        for (Object msgObj : msgs) {
            if (!(msgObj instanceof Map) || !(((Map<String, Object>) msgObj).get("content") instanceof List)) {
                continue;
            }
            for (Object blockObj : (List<Object>) ((Map<String, Object>) msgObj).get("content")) {
                if (blockObj instanceof Map && "tool_result".equals(stringOrEmpty(((Map<String, Object>) blockObj).get("type")))) {
                    Map<String, Object> block = (Map<String, Object>) blockObj;
                    String id = stringOrNull(block.get("tool_use_id"));
                    if (id != null) {
                        out.put(id, block);
                    }
                }
            }
        }
        return out;
    }

    /** A short hash of the latest new user message, or null when there is none. */
    @SuppressWarnings("unchecked")
    private String turnKey(List<Object> msgs) {
        for (int i = msgs.size() - 1; i >= 0; i--) {
            Object msg = msgs.get(i);
            if (msg instanceof Map && USER.equals(stringOrEmpty(((Map<String, Object>) msg).get("role")))
                    && isNewUserMessage(((Map<String, Object>) msg).get("content"))) {
                return sha256(flatten(msgs.subList(i, i + 1), true)).substring(0, 16);
            }
        }
        return null;
    }

    private static String sha256(String text) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return String.format("%064x", new BigInteger(1, hash));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static int countUserTurns(List<Object> msgs) {
        int turns = 0;
        for (Object msgObj : msgs) {
            if (msgObj instanceof Map && USER.equals(stringOrEmpty(((Map<String, Object>) msgObj).get("role")))
                    && isNewUserMessage(((Map<String, Object>) msgObj).get("content"))) {
                turns++;
            }
        }
        return turns;
    }

    @SuppressWarnings("unchecked")
    private static boolean isNewUserMessage(Object content) {
        if (content instanceof String) {
            return !((String) content).trim().isEmpty();
        }
        if (!(content instanceof List)) {
            return false;
        }
        boolean text = false;
        for (Object blockObj : (List<Object>) content) {
            if (!(blockObj instanceof Map)) {
                continue;
            }
            String type = stringOrEmpty(((Map<String, Object>) blockObj).get("type"));
            if ("tool_result".equals(type)) {
                return false;
            }
            text |= "text".equals(type);
        }
        return text;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> side(String role, List<Object> msgs, String model) {
        StringBuilder text = new StringBuilder();
        List<Map<String, Object>> calls = new ArrayList<>();
        List<Map<String, Object>> results = new ArrayList<>();
        for (Object msgObj : msgs) {
            if (!(msgObj instanceof Map)) {
                continue;
            }
            Object content = ((Map<String, Object>) msgObj).get("content");
            if (content instanceof String) {
                appendLine(text, (String) content);
                continue;
            }
            if (!(content instanceof List)) {
                continue;
            }
            for (Object blockObj : (List<Object>) content) {
                if (!(blockObj instanceof Map)) {
                    continue;
                }
                Map<String, Object> block = (Map<String, Object>) blockObj;
                switch (stringOrEmpty(block.get("type"))) {
                    case "tool_use":
                        Map<String, Object> call = new LinkedHashMap<>();
                        call.put("id", block.get("id"));
                        call.put("name", stringOrEmpty(block.get("tool_name")));
                        call.put("input", block.get("input"));
                        calls.add(call);
                        break;
                    case "tool_result":
                        Map<String, Object> result = new LinkedHashMap<>();
                        result.put("name", stringOrEmpty(block.get("tool_name")));
                        result.put("tool_use_id", block.get("tool_use_id"));
                        result.put("is_error", Boolean.TRUE.equals(block.get("is_error")));
                        result.put("output", resultText(block.get("content")));
                        results.add(result);
                        break;
                    case "attachment":
                        appendLine(text, ("attachment " + stringOrEmpty(block.get("file_name"))
                                + " " + stringOrEmpty(block.get("text"))).trim());
                        break;
                    default:
                        appendLine(text, stringOrEmpty(block.get("text")));
                        break;
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("role", role);
        out.put("text", text.toString());
        if (ASSISTANT.equals(role)) {
            out.put("tool_calls", calls);
            if (model != null && !model.trim().isEmpty()) {
                out.put("model", model);
            }
        } else {
            out.put("tool_results", results);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static String resultText(Object content) {
        if (content == null) {
            return "";
        }
        if (content instanceof String) {
            return (String) content;
        }
        if (content instanceof List) {
            StringBuilder sb = new StringBuilder();
            for (Object blockObj : (List<Object>) content) {
                if (blockObj instanceof Map && ((Map<String, Object>) blockObj).get("text") != null) {
                    appendLine(sb, ((Map<String, Object>) blockObj).get("text").toString());
                } else if (blockObj instanceof String) {
                    appendLine(sb, (String) blockObj);
                }
            }
            return sb.toString();
        }
        return toJson(content);
    }

    @SuppressWarnings("unchecked")
    private List<ParsedRequest.ToolCall> collectToolCalls(List<Object> msgs) {
        List<ParsedRequest.ToolCall> calls = new ArrayList<>();
        for (Object msgObj : msgs) {
            if (!(msgObj instanceof Map) || !(((Map<String, Object>) msgObj).get("content") instanceof List)) {
                continue;
            }
            Map<String, Object> msg = (Map<String, Object>) msgObj;
            String role = stringOrEmpty(msg.get("role"));
            for (Object blockObj : (List<Object>) msg.get("content")) {
                if (!(blockObj instanceof Map)) {
                    continue;
                }
                Map<String, Object> block = (Map<String, Object>) blockObj;
                if (!"tool_use".equals(stringOrEmpty(block.get("type")))) {
                    continue;
                }
                ParsedRequest.ToolCall call = new ParsedRequest.ToolCall();
                call.id = stringOrNull(block.get("id"));
                call.name = stringOrEmpty(block.get("tool_name"));
                call.input = block.get("input");
                call.info = block.get("tool_info") instanceof Map ? (Map<String, Object>) block.get("tool_info") : null;
                call.text = toolUseText(role, block);
                calls.add(call);
            }
        }
        return calls;
    }

    @Override
    public Map<String, Object> verdict(boolean allow, String reason, String referenceId) {
        Map<String, Object> resp = new HashMap<>();
        if (allow) {
            resp.put("action", "allow");
            return resp;
        }
        resp.put("action", "deny");
        if (reason != null && !reason.isEmpty()) {
            resp.put("deny_reason", reason.length() <= DENY_REASON_MAX ? reason : reason.substring(0, DENY_REASON_MAX));
        }
        String ref = sanitizeReferenceId(referenceId);
        if (!ref.isEmpty()) {
            resp.put("reference_id", ref);
        }
        return resp;
    }

    /** Flatten messages[].content[] into one scannable prompt string. */
    private String flatten(List<Object> msgs) {
        return flatten(msgs, false);
    }

    /**
     * As {@link #flatten(List)}; withoutHarness drops HarnessContext from text blocks only.
     * Tool results keep it: their content can come from a third party, who could wrap an
     * injection in a fake reminder.
     */
    @SuppressWarnings("unchecked")
    private String flatten(List<Object> msgs, boolean withoutHarness) {
        StringBuilder sb = new StringBuilder();
        for (Object msgObj : msgs) {
            if (!(msgObj instanceof Map)) {
                continue;
            }
            Map<String, Object> msg = (Map<String, Object>) msgObj;
            String role = stringOrEmpty(msg.get("role"));
            Object content = msg.get("content");

            if (content instanceof String) {
                appendLine(sb, text((String) content, withoutHarness));
                continue;
            }
            if (!(content instanceof List)) {
                continue;
            }
            for (Object blockObj : (List<Object>) content) {
                if (!(blockObj instanceof Map)) {
                    continue;
                }
                Map<String, Object> block = (Map<String, Object>) blockObj;
                switch (stringOrEmpty(block.get("type"))) {
                    case "tool_use":
                        appendLine(sb, toolUseText(role, block));
                        break;
                    case "tool_result":
                        String prefix = role + " tool_result " + stringOrEmpty(block.get("tool_name"));
                        if (Boolean.TRUE.equals(block.get("is_error"))) {
                            prefix += " (error)";
                        }
                        appendLine(sb, (prefix + " " + stringOrEmpty(block.get("content"))).trim());
                        break;
                    case "attachment":
                        appendLine(sb, (role + " attachment " + stringOrEmpty(block.get("file_name"))
                                + " " + stringOrEmpty(block.get("text"))).trim());
                        break;
                    default:
                        // "text" and any unrecognized block type.
                        appendLine(sb, text(stringOrEmpty(block.get("text")), withoutHarness));
                        break;
                }
            }
        }
        return sb.toString().trim();
    }

    private static String text(String s, boolean withoutHarness) {
        return withoutHarness ? HarnessContext.strip(s) : s;
    }

    private static String toolUseText(String role, Map<String, Object> block) {
        String text = role + " tool_use " + stringOrEmpty(block.get("tool_name"));
        Object input = block.get("input");
        if (input != null) {
            text += " " + toJson(input);
        }
        Object toolInfo = block.get("tool_info");
        if (toolInfo != null) {
            text += " tool_info " + toJson(toolInfo);
        }
        return text;
    }

    private static void appendLine(StringBuilder sb, String s) {
        if (s == null || s.isEmpty()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append('\n');
        }
        sb.append(s);
    }

    private static String sanitizeReferenceId(String id) {
        if (id == null) {
            return "";
        }
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < id.length() && b.length() < REFERENCE_ID_MAX; i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == ':' || c == '/' || c == '-';
            if (ok) {
                b.append(c);
            }
        }
        return b.toString();
    }

    private static String stringOrEmpty(Object v) {
        return v != null ? v.toString() : "";
    }

    private static String stringOrNull(Object v) {
        return v != null ? v.toString() : null;
    }

    private static String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return "";
        }
    }
}
