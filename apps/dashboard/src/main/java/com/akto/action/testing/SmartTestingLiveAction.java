package com.akto.action.testing;

import com.akto.action.UserAction;
import com.akto.dao.context.Context;
import com.akto.dao.testing.SmartTestingEventDao;
import com.akto.dao.testing.SmartTestingMessageDao;
import com.akto.dao.testing.SmartTestingRunDao;
import com.akto.dao.testing.TestingRunResultSummariesDao;
import com.akto.dto.User;
import com.akto.dto.testing.SmartTestingEvent;
import com.akto.dto.testing.SmartTestingMessage;
import com.akto.dto.testing.SmartTestingRun;
import com.akto.dto.testing.TestingRun;
import com.akto.dto.testing.TestingRunResultSummary;
import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;
import org.apache.commons.lang3.StringUtils;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The live view of a test run's smart testing: every API's agent steps in one conversation, and messages from the
 * person watching, which every agent of the run reads (including agents of APIs that start later).
 */
public class SmartTestingLiveAction extends UserAction {

    static final int MAX_RUNS = 500;
    static final int MAX_EVENTS = 2000;
    static final int MAX_MESSAGES = 200;
    static final int MAX_MESSAGE_CHARS = 2000;
    // first line of a message about one API; smart testing gives such a message only to that API's tests
    static final String API_SCOPE = "@api ";

    // the workspace's poll (fetchSmartTestingRunState): runs changed since a cursor, a page at a time, each with its
    // numbers; a test's steps only when the watcher opens its API (fetchSmartTestingRunEvents), a page at a time
    static final int RUNS_PAGE = 500;
    static final int EVENTS_PAGE = 300;
    static final int MAX_RUN_KEYS = 20;
    static final int MAX_FINDING_CHARS = 500;
    private static final String VULNERABLE = "Vulnerable:";

    // request
    private String testingRunResultSummaryHexId;
    private int runsAfterTs; // runs updated at or after this time …
    private String runsAfterId; // … and, within that second, after this run (while paging)
    private int messagesAfterTs;
    private int repliesAfterTs;
    private List<String> runKeys; // the tests whose steps are wanted
    private List<Integer> afterSeqs; // per run key: steps after this one (0: the newest page and the run's findings)
    private int beforeSeq; // with one run key: the page of steps before this one
    private int afterTs; // events at or after this time (seconds); the client drops the ones it already has
    private String text;
    private String apiMethod; // with apiUrl: a message about one API, which only that API's tests read
    private String apiUrl;

    // response
    private List<SmartTestingRun> smartTestingRuns;
    private List<SmartTestingEvent> smartTestingEvents;
    private List<SmartTestingMessage> smartTestingMessages;
    private String summaryState; // the test run's state: messages are taken only while it is scheduled or running
    private List<Map<String, Object>> runSummaries; // per run: requests, attempts, vulnerable, finding, skipReason
    private boolean runsHasMore; // more changed runs than one page: poll again at once from runsCursor…
    private int runsCursorTs;
    private String runsCursorId;
    private long totalRuns; // the test run's tests, so the view can say when it has them all
    private List<Map<String, Object>> runPages; // per run key: hasNewer, hasEarlier

    private String summaryId() {
        return StringUtils.trimToEmpty(testingRunResultSummaryHexId);
    }

    private String stateOfSummary() {
        if (!ObjectId.isValid(summaryId())) return null;
        TestingRunResultSummary summary = TestingRunResultSummariesDao.instance.findOne(
                Filters.eq("_id", new ObjectId(summaryId())), Projections.include(TestingRunResultSummary.STATE));
        return summary == null || summary.getState() == null ? null : summary.getState().name();
    }

    private static boolean isOpen(String state) {
        return state == null || TestingRun.State.RUNNING.name().equals(state) || TestingRun.State.SCHEDULED.name().equals(state);
    }

    /** The run's APIs (newest first), their steps since afterTs, and the messages sent to the run. */
    public String fetchSmartTestingLive() {
        if (summaryId().isEmpty()) {
            addActionError("Test run summary is required");
            return ERROR.toUpperCase();
        }
        smartTestingRuns = SmartTestingRunDao.instance.findAll(
                Filters.eq(SmartTestingRun.TESTING_RUN_RESULT_SUMMARY_ID, summaryId()),
                0, MAX_RUNS, Sorts.descending(SmartTestingRun.STARTED_TS));
        List<String> runKeys = new ArrayList<>();
        for (SmartTestingRun run : smartTestingRuns) {
            runKeys.add(run.getRunKey());
        }
        smartTestingEvents = runKeys.isEmpty() ? new ArrayList<>() : SmartTestingEventDao.instance.findAll(
                Filters.and(Filters.in(SmartTestingEvent.RUN_KEY, runKeys), Filters.gte(SmartTestingEvent.TIMESTAMP, Math.max(afterTs, 0))),
                0, MAX_EVENTS, Sorts.ascending(SmartTestingEvent.TIMESTAMP, SmartTestingEvent.SEQ));
        // the newest MAX_MESSAGES, oldest first
        smartTestingMessages = SmartTestingMessageDao.instance.findAll(
                Filters.eq(SmartTestingMessage.RUN_KEY, SmartTestingMessage.summaryRunKey(summaryId())),
                0, MAX_MESSAGES, Sorts.descending(SmartTestingMessage.TIMESTAMP));
        Collections.reverse(smartTestingMessages);
        summaryState = stateOfSummary();
        return SUCCESS.toUpperCase();
    }

    /**
     * What the workspace shows before an API is opened: the runs changed since the cursor (a page at a time, oldest
     * change first), each run's numbers, the messages and the replies to them since their cursors, and the run's state.
     * Runs still running are always included, so their numbers stay current.
     */
    public String fetchSmartTestingRunState() {
        if (summaryId().isEmpty()) {
            addActionError("Test run summary is required");
            return ERROR.toUpperCase();
        }
        Bson ofSummary = Filters.eq(SmartTestingRun.TESTING_RUN_RESULT_SUMMARY_ID, summaryId());
        Bson changed = Filters.gte(SmartTestingRun.UPDATED_TS, Math.max(runsAfterTs, 0));
        if (ObjectId.isValid(StringUtils.trimToEmpty(runsAfterId))) {
            changed = Filters.or(Filters.gt(SmartTestingRun.UPDATED_TS, runsAfterTs),
                    Filters.and(Filters.eq(SmartTestingRun.UPDATED_TS, runsAfterTs), Filters.gt(SmartTestingRun.ID, new ObjectId(runsAfterId))));
        }
        smartTestingRuns = SmartTestingRunDao.instance.findAll(Filters.and(ofSummary, changed),
                0, RUNS_PAGE + 1, Sorts.ascending(SmartTestingRun.UPDATED_TS, SmartTestingRun.ID));
        runsHasMore = smartTestingRuns.size() > RUNS_PAGE;
        if (runsHasMore) smartTestingRuns = new ArrayList<>(smartTestingRuns.subList(0, RUNS_PAGE));
        if (!smartTestingRuns.isEmpty()) {
            SmartTestingRun last = smartTestingRuns.get(smartTestingRuns.size() - 1);
            runsCursorTs = last.getUpdatedTs();
            runsCursorId = last.getId() == null ? null : last.getId().toHexString();
        } else {
            runsCursorTs = runsAfterTs;
        }
        if (runsAfterTs > 0 && !runsHasMore) {
            // a run whose agent writes without touching its run's time: kept current while it runs
            Set<String> have = new HashSet<>();
            for (SmartTestingRun run : smartTestingRuns) have.add(run.getRunKey());
            for (SmartTestingRun run : SmartTestingRunDao.instance.findAll(Filters.and(ofSummary,
                    Filters.eq(SmartTestingRun.STATUS, SmartTestingRun.Status.RUNNING.name())), 0, RUNS_PAGE, null)) {
                if (have.add(run.getRunKey())) smartTestingRuns.add(run);
            }
        }
        List<String> keys = new ArrayList<>();
        for (SmartTestingRun run : smartTestingRuns) keys.add(run.getRunKey());
        runSummaries = summariesOf(keys);
        totalRuns = SmartTestingRunDao.instance.count(ofSummary);

        smartTestingMessages = SmartTestingMessageDao.instance.findAll(Filters.and(
                Filters.eq(SmartTestingMessage.RUN_KEY, SmartTestingMessage.summaryRunKey(summaryId())),
                Filters.gte(SmartTestingMessage.TIMESTAMP, Math.max(messagesAfterTs, 0))),
                0, MAX_MESSAGES, Sorts.descending(SmartTestingMessage.TIMESTAMP));
        Collections.reverse(smartTestingMessages);
        smartTestingEvents = new ArrayList<>();
        if (!smartTestingMessages.isEmpty() || repliesAfterTs > 0) {
            List<String> all = new ArrayList<>();
            for (SmartTestingRun run : SmartTestingRunDao.instance.findAll(ofSummary, Projections.include(SmartTestingRun.RUN_KEY))) {
                all.add(run.getRunKey());
            }
            if (!all.isEmpty()) {
                smartTestingEvents = SmartTestingEventDao.instance.findAll(Filters.and(Filters.in(SmartTestingEvent.RUN_KEY, all),
                        Filters.gte(SmartTestingEvent.TIMESTAMP, Math.max(repliesAfterTs, 0)), Filters.eq(SmartTestingEvent.PHASE, "reply")),
                        0, MAX_MESSAGES, Sorts.ascending(SmartTestingEvent.TIMESTAMP, SmartTestingEvent.SEQ));
            }
        }
        summaryState = stateOfSummary();
        return SUCCESS.toUpperCase();
    }

    /** Each run's numbers: requests sent, attempts, attempts proven vulnerable, the first finding and why it was skipped. */
    private List<Map<String, Object>> summariesOf(List<String> keys) {
        List<Map<String, Object>> summaries = new ArrayList<>();
        if (keys.isEmpty()) return summaries;
        Map<String, Map<String, Object>> byKey = new LinkedHashMap<>();
        for (String key : keys) {
            Map<String, Object> summary = new HashMap<>();
            summary.put("runKey", key);
            summary.put("requests", 0);
            summary.put("attempts", 0);
            summary.put("vulnerable", 0);
            byKey.put(key, summary);
        }
        List<Bson> pipeline = Arrays.asList(
                Aggregates.match(Filters.and(Filters.in(SmartTestingEvent.RUN_KEY, keys),
                        Filters.in(SmartTestingEvent.PHASE, Arrays.asList("plan", "action", "observation", "validation")))),
                Aggregates.group(new Document("r", "$" + SmartTestingEvent.RUN_KEY).append("a", "$" + SmartTestingEvent.ATTEMPT),
                        Accumulators.sum("requests", new Document("$cond", Arrays.asList(
                                new Document("$eq", Arrays.asList("$" + SmartTestingEvent.PHASE, "action")), 1, 0)))),
                Aggregates.group("$_id.r", Accumulators.sum("requests", "$requests"),
                        Accumulators.sum("attempts", new Document("$cond", Arrays.asList(
                                new Document("$gt", Arrays.asList("$_id.a", 0)), 1, 0)))));
        for (Document row : SmartTestingEventDao.instance.getMCollection().aggregate(pipeline, Document.class)) {
            Map<String, Object> summary = byKey.get(row.getString("_id"));
            if (summary == null) continue;
            summary.put("requests", ((Number) row.get("requests")).intValue());
            summary.put("attempts", ((Number) row.get("attempts")).intValue());
        }
        Map<String, Set<Integer>> vulnerableAttempts = new HashMap<>();
        for (SmartTestingEvent event : SmartTestingEventDao.instance.findAll(Filters.and(Filters.in(SmartTestingEvent.RUN_KEY, keys),
                Filters.eq(SmartTestingEvent.PHASE, "validation"), Filters.regex(SmartTestingEvent.CONTENT, "^" + Pattern.quote(VULNERABLE))),
                0, 10_000, Sorts.ascending(SmartTestingEvent.RUN_KEY, SmartTestingEvent.SEQ))) {
            Map<String, Object> summary = byKey.get(event.getRunKey());
            if (summary == null || !vulnerableAttempts.computeIfAbsent(event.getRunKey(), k -> new HashSet<>()).add(event.getAttempt())) continue;
            summary.put("vulnerable", (Integer) summary.get("vulnerable") + 1);
            if (!summary.containsKey("finding")) {
                summary.put("finding", StringUtils.abbreviate(StringUtils.trimToEmpty(event.getContent().substring(VULNERABLE.length())), MAX_FINDING_CHARS));
            }
        }
        summaries.addAll(byKey.values());
        return summaries;
    }

    /**
     * The steps of the tests of an opened API, a page at a time. Per run key: the steps after afterSeq (oldest first),
     * or, the first time (afterSeq 0), its newest page and every step of the attempts it proved vulnerable, so its
     * findings show however long it ran. With one run key and beforeSeq: the page of steps before it.
     */
    public String fetchSmartTestingRunEvents() {
        List<String> keys = runKeys == null ? Collections.emptyList() : runKeys;
        if (summaryId().isEmpty() || keys.isEmpty() || keys.size() > MAX_RUN_KEYS) {
            addActionError("Test run summary and up to " + MAX_RUN_KEYS + " tests are required");
            return ERROR.toUpperCase();
        }
        // only tests of this test run
        Set<String> ofRun = new HashSet<>();
        for (SmartTestingRun run : SmartTestingRunDao.instance.findAll(Filters.and(
                Filters.eq(SmartTestingRun.TESTING_RUN_RESULT_SUMMARY_ID, summaryId()), Filters.in(SmartTestingRun.RUN_KEY, keys)),
                Projections.include(SmartTestingRun.RUN_KEY))) {
            ofRun.add(run.getRunKey());
        }
        smartTestingEvents = new ArrayList<>();
        runPages = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            String key = keys.get(i);
            if (!ofRun.contains(key)) continue;
            int after = afterSeqs != null && i < afterSeqs.size() && afterSeqs.get(i) != null ? afterSeqs.get(i) : 0;
            Bson ofKey = Filters.eq(SmartTestingEvent.RUN_KEY, key);
            Map<String, Object> page = new HashMap<>();
            page.put("runKey", key);
            List<SmartTestingEvent> found;
            if (beforeSeq > 0 && keys.size() == 1) {
                found = SmartTestingEventDao.instance.findAll(Filters.and(ofKey, Filters.lt(SmartTestingEvent.SEQ, beforeSeq)),
                        0, EVENTS_PAGE + 1, Sorts.descending(SmartTestingEvent.SEQ));
                page.put("hasEarlier", found.size() > EVENTS_PAGE);
                if (found.size() > EVENTS_PAGE) found = new ArrayList<>(found.subList(0, EVENTS_PAGE));
                Collections.reverse(found);
            } else if (after > 0) {
                found = SmartTestingEventDao.instance.findAll(Filters.and(ofKey, Filters.gt(SmartTestingEvent.SEQ, after)),
                        0, EVENTS_PAGE + 1, Sorts.ascending(SmartTestingEvent.SEQ));
                page.put("hasNewer", found.size() > EVENTS_PAGE);
                if (found.size() > EVENTS_PAGE) found = new ArrayList<>(found.subList(0, EVENTS_PAGE));
            } else {
                found = SmartTestingEventDao.instance.findAll(ofKey, 0, EVENTS_PAGE + 1, Sorts.descending(SmartTestingEvent.SEQ));
                boolean earlier = found.size() > EVENTS_PAGE;
                if (earlier) found = new ArrayList<>(found.subList(0, EVENTS_PAGE));
                Collections.reverse(found);
                page.put("hasEarlier", earlier);
                if (earlier) found = withFindings(key, found);
            }
            smartTestingEvents.addAll(found);
            runPages.add(page);
        }
        return SUCCESS.toUpperCase();
    }

    /** A run's newest page plus every step of its attempts proven vulnerable that the page does not hold. */
    private List<SmartTestingEvent> withFindings(String key, List<SmartTestingEvent> page) {
        Set<Integer> attempts = new HashSet<>();
        for (SmartTestingEvent event : SmartTestingEventDao.instance.findAll(Filters.and(Filters.eq(SmartTestingEvent.RUN_KEY, key),
                Filters.eq(SmartTestingEvent.PHASE, "validation"), Filters.regex(SmartTestingEvent.CONTENT, "^" + Pattern.quote(VULNERABLE))),
                Projections.include(SmartTestingEvent.ATTEMPT))) {
            if (event.getAttempt() > 0) attempts.add(event.getAttempt());
        }
        if (attempts.isEmpty()) return page;
        int first = page.isEmpty() ? Integer.MAX_VALUE : page.get(0).getSeq();
        List<SmartTestingEvent> merged = new ArrayList<>(SmartTestingEventDao.instance.findAll(Filters.and(
                Filters.eq(SmartTestingEvent.RUN_KEY, key), Filters.in(SmartTestingEvent.ATTEMPT, attempts), Filters.lt(SmartTestingEvent.SEQ, first)),
                0, EVENTS_PAGE, Sorts.ascending(SmartTestingEvent.SEQ)));
        merged.addAll(page);
        return merged;
    }

    /** A message to every agent of the run, or (with apiMethod and apiUrl) to the agents testing one API. */
    public String sendSmartTestingRunMessage() {
        String message = StringUtils.trimToEmpty(text);
        if (summaryId().isEmpty() || message.isEmpty()) {
            addActionError("Test run summary and message are required");
            return ERROR.toUpperCase();
        }
        if (message.length() > MAX_MESSAGE_CHARS) {
            addActionError("Message is longer than " + MAX_MESSAGE_CHARS + " characters");
            return ERROR.toUpperCase();
        }
        if (!isOpen(stateOfSummary())) {
            addActionError("This test run is not running, so its agents cannot read messages");
            return ERROR.toUpperCase();
        }
        String method = StringUtils.trimToEmpty(apiMethod).toUpperCase();
        String url = StringUtils.trimToEmpty(apiUrl);
        if (!method.isEmpty() || !url.isEmpty()) {
            if (!method.matches("[A-Z]{3,10}") || url.isEmpty() || url.contains("\n") || url.length() > 2000) {
                addActionError("The API of the message is not valid");
                return ERROR.toUpperCase();
            }
            message = API_SCOPE + method + " " + url + "\n" + message;
        }
        User user = getSUser();
        SmartTestingMessage doc = new SmartTestingMessage();
        doc.setRunKey(SmartTestingMessage.summaryRunKey(summaryId()));
        doc.setKind(SmartTestingMessage.Kind.MESSAGE);
        doc.setText(message);
        doc.setTimestamp(Context.now());
        doc.setCreatedBy(user == null ? null : user.getLogin());
        SmartTestingMessageDao.instance.insertOne(doc);
        return SUCCESS.toUpperCase();
    }

    public void setTestingRunResultSummaryHexId(String testingRunResultSummaryHexId) { this.testingRunResultSummaryHexId = testingRunResultSummaryHexId; }
    public void setAfterTs(int afterTs) { this.afterTs = afterTs; }
    public void setRunsAfterTs(int runsAfterTs) { this.runsAfterTs = runsAfterTs; }
    public void setRunsAfterId(String runsAfterId) { this.runsAfterId = runsAfterId; }
    public void setMessagesAfterTs(int messagesAfterTs) { this.messagesAfterTs = messagesAfterTs; }
    public void setRepliesAfterTs(int repliesAfterTs) { this.repliesAfterTs = repliesAfterTs; }
    public void setRunKeys(List<String> runKeys) { this.runKeys = runKeys; }
    public void setAfterSeqs(List<Integer> afterSeqs) { this.afterSeqs = afterSeqs; }
    public void setBeforeSeq(int beforeSeq) { this.beforeSeq = beforeSeq; }
    public void setText(String text) { this.text = text; }
    public void setApiMethod(String apiMethod) { this.apiMethod = apiMethod; }
    public void setApiUrl(String apiUrl) { this.apiUrl = apiUrl; }

    public List<SmartTestingRun> getSmartTestingRuns() { return smartTestingRuns; }
    public List<SmartTestingEvent> getSmartTestingEvents() { return smartTestingEvents; }
    public List<SmartTestingMessage> getSmartTestingMessages() { return smartTestingMessages; }
    public String getSummaryState() { return summaryState; }
    public List<Map<String, Object>> getRunSummaries() { return runSummaries; }
    public boolean isRunsHasMore() { return runsHasMore; }
    public int getRunsCursorTs() { return runsCursorTs; }
    public String getRunsCursorId() { return runsCursorId; }
    public long getTotalRuns() { return totalRuns; }
    public List<Map<String, Object>> getRunPages() { return runPages; }
}
