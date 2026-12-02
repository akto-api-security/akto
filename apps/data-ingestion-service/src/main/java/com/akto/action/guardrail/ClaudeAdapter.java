package com.akto.action.guardrail;

import com.akto.utils.HarnessContext;
import com.fasterxml.jackson.databind.ObjectMapper;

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
            msgs = msgs.subList(msgs.size() - 1, msgs.size());
            List<ParsedRequest.ToolCall> calls = collectToolCalls(msgs);
            frame.toolCalls = calls.isEmpty() ? null : calls;
            frame.newMessages = normalize(msgs);
        }
        frame.prompt = flatten(msgs);
        if (!toolCall) {
            splitAtLastResponse(frame, msgs);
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
    @SuppressWarnings("unchecked")
    private void splitAtLastResponse(ParsedRequest frame, List<Object> msgs) {
        List<Object> judged = msgs;
        int lastAssistant = -1;
        for (int i = msgs.size() - 1; i >= 0; i--) {
            Object m = msgs.get(i);
            if (m instanceof Map && "assistant".equals(stringOrEmpty(((Map<String, Object>) m).get("role")))) {
                lastAssistant = i;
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
        frame.newMessages = normalize(msgs.subList(Math.max(lastAssistant, 0), msgs.size()));
        frame.userTurns = countUserTurns(msgs);
    }

    @SuppressWarnings("unchecked")
    private static int countUserTurns(List<Object> msgs) {
        int turns = 0;
        for (Object msgObj : msgs) {
            if (!(msgObj instanceof Map)) {
                continue;
            }
            Map<String, Object> msg = (Map<String, Object>) msgObj;
            if ("user".equals(stringOrEmpty(msg.get("role"))) && !userText(msg.get("content")).isEmpty()) {
                turns++;
            }
        }
        return turns;
    }

    @SuppressWarnings("unchecked")
    private static String userText(Object content) {
        if (content instanceof String) {
            return HarnessContext.strip((String) content);
        }
        if (!(content instanceof List)) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Object blockObj : (List<Object>) content) {
            if (blockObj instanceof Map && "text".equals(stringOrEmpty(((Map<String, Object>) blockObj).get("type")))) {
                appendLine(sb, HarnessContext.strip(stringOrEmpty(((Map<String, Object>) blockObj).get("text"))));
            }
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> normalize(List<Object> msgs) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object msgObj : msgs) {
            if (!(msgObj instanceof Map)) {
                continue;
            }
            Map<String, Object> msg = (Map<String, Object>) msgObj;
            StringBuilder text = new StringBuilder();
            List<Map<String, Object>> calls = new ArrayList<>();
            List<Map<String, Object>> results = new ArrayList<>();
            Object content = msg.get("content");
            if (content instanceof String) {
                appendLine(text, HarnessContext.strip((String) content));
            } else if (content instanceof List) {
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
                            result.put("tool_use_id", block.get("tool_use_id"));
                            result.put("name", stringOrEmpty(block.get("tool_name")));
                            result.put("output", block.get("content"));
                            result.put("is_error", Boolean.TRUE.equals(block.get("is_error")));
                            results.add(result);
                            break;
                        case "attachment":
                            appendLine(text, ("attachment " + stringOrEmpty(block.get("file_name"))
                                    + " " + stringOrEmpty(block.get("text"))).trim());
                            break;
                        default:
                            appendLine(text, HarnessContext.strip(stringOrEmpty(block.get("text"))));
                            break;
                    }
                }
            }
            if (text.length() == 0 && calls.isEmpty() && results.isEmpty()) {
                continue;
            }
            Map<String, Object> normalized = new LinkedHashMap<>();
            normalized.put("role", stringOrEmpty(msg.get("role")));
            normalized.put("content", text.toString());
            if (!calls.isEmpty()) {
                normalized.put("tool_calls", calls);
            }
            if (!results.isEmpty()) {
                normalized.put("tool_results", results);
            }
            out.add(normalized);
        }
        return out;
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
