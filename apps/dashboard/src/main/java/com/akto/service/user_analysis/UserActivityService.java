package com.akto.service.user_analysis;

import com.akto.dao.agentic_sessions.TraceSummaryDao;
import com.akto.dto.agentic_sessions.TraceSummary;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * One page of a user's Recent activity: the user's summarised traces, newest first, with an opaque
 * cursor for the next page. Prompt-derived text (title, summary) is only included for admins.
 */
public final class UserActivityService {

    public static final int MAX_LIMIT = 50;
    public static final long MAX_WINDOW_MS = 30L * 24 * 60 * 60 * 1000;
    public static final long DEFAULT_WINDOW_MS = 7L * 24 * 60 * 60 * 1000;
    public static final long DEMO_ACCOUNT_TS = 501L * 24 * 60 * 60 * 1000;

    private UserActivityService() {}

    /** Fetches the trace rows; lets tests run without a database. */
    public interface Finder {
        List<TraceSummary> find(Collection<String> usersLower, String deviceId, Boolean atlas, long startMs, long endMs,
                                Long cursorLatestTs, String cursorId, int limit);
    }

    public static final Finder DAO_FINDER = TraceSummaryDao.instance::findActivity;

    /** @param userNames the traffic usernames of one person, as resolved by {@link TrafficUserNames} */
    public static Map<String, Object> page(Finder finder, Collection<String> userNames, String deviceId, Boolean atlas,
                                           long startMs, long endMs, String cursor, int limit, boolean includeContent) {
        int pageSize = Math.max(1, Math.min(limit, MAX_LIMIT));
        Long cursorTs = null;
        String cursorId = null;
        if (cursor != null && !cursor.isEmpty()) {
            Object[] c = decodeCursor(cursor);
            cursorTs = (Long) c[0];
            cursorId = (String) c[1];
        }

        // One lookahead row says whether another page exists without an extra query.
        List<TraceSummary> rows = finder.find(lowerCased(userNames), deviceId, atlas, startMs, endMs,
            cursorTs, cursorId, pageSize + 1);
        boolean more = rows.size() > pageSize;
        List<TraceSummary> pageRows = more ? rows.subList(0, pageSize) : rows;

        List<Map<String, Object>> entries = new ArrayList<>();
        for (TraceSummary t : pageRows) entries.add(toEntry(t, includeContent));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("entries", entries);
        out.put("nextCursor", more ? encodeCursor(pageRows.get(pageRows.size() - 1)) : null);
        return out;
    }

    private static List<String> lowerCased(Collection<String> names) {
        List<String> out = new ArrayList<>();
        if (names != null) for (String n : names) if (n != null && !n.isEmpty()) out.add(n.toLowerCase(Locale.ROOT));
        return out;
    }

    private static Map<String, Object> toEntry(TraceSummary t, boolean includeContent) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("traceId", t.getId());
        m.put("sessionIdentifier", t.getSessionIdentifier());
        m.put("serviceId", t.getServiceId());
        m.put("deviceId", t.getDeviceId());
        m.put("firstTs", t.getFirstTs());
        m.put("latestTs", t.getLatestTs());
        List<Map<String, String>> topics = new ArrayList<>();
        if (t.getTopics() != null) {
            for (TraceSummary.Topic tp : t.getTopics()) {
                Map<String, String> tm = new LinkedHashMap<>();
                tm.put("topic", tp.getTopic());
                tm.put("subTopic", tp.getSubTopic());
                topics.add(tm);
            }
        }
        m.put("topics", topics);
        // Policy names are configuration, not prompt content: shown to everyone who can see the trace row.
        m.put("guardrailViolated", t.isGuardrailViolated());
        List<String> policies = t.getGuardrailPolicies() == null ? new ArrayList<>() : t.getGuardrailPolicies();
        m.put("guardrailPolicies", policies.subList(0, Math.min(policies.size(), TraceSummary.MAX_GUARDRAIL_POLICIES)));
        if (includeContent) {
            m.put("title", t.getTitle());
            m.put("summary", t.getSummary());
        }
        return m;
    }

    static String encodeCursor(TraceSummary last) {
        String raw = last.getLatestTs() + "|" + last.getId();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** @throws IllegalArgumentException when the cursor was not produced by encodeCursor */
    static Object[] decodeCursor(String cursor) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            int bar = raw.indexOf('|');
            if (bar <= 0 || bar == raw.length() - 1) throw new IllegalArgumentException("bad cursor");
            return new Object[]{Long.parseLong(raw.substring(0, bar)), raw.substring(bar + 1)};
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid cursor");
        }
    }
}
