package com.akto.gpt.handlers.gpt_prompts;

import com.mongodb.BasicDBObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FalsePositiveVerifierPromptHandlerTest {

    @Test
    void parsesCleanJson() {
        BasicDBObject r = FalsePositiveVerifierPromptHandler.parseVerdict(
            "{\"verdict\":\"FALSE_POSITIVE\",\"confidence\":92,\"reason\":\"Attack request got 401\"}");
        assertEquals("FALSE_POSITIVE", r.getString("verdict"));
        assertEquals(92, r.getInt("confidence"));
        assertEquals("Attack request got 401", r.getString("reason"));
        assertFalse(r.containsField("error"));
    }

    @Test
    void parsesJsonWrappedInMarkdownFence() {
        BasicDBObject r = FalsePositiveVerifierPromptHandler.parseVerdict(
            "```json\n{\"verdict\":\"TRUE_POSITIVE\",\"confidence\":80,\"reason\":\"Other user's data returned\"}\n```");
        assertEquals("TRUE_POSITIVE", r.getString("verdict"));
    }

    @Test
    void normalisesLowerCaseAndSpacedVerdict() {
        BasicDBObject r = FalsePositiveVerifierPromptHandler.parseVerdict(
            "{\"verdict\":\"false positive\",\"confidence\":75,\"reason\":\"x\"}");
        assertEquals("FALSE_POSITIVE", r.getString("verdict"));
    }

    @Test
    void missingConfidenceIsZeroAndOutOfRangeIsClamped() {
        assertEquals(0, FalsePositiveVerifierPromptHandler.parseVerdict(
            "{\"verdict\":\"FALSE_POSITIVE\",\"reason\":\"x\"}").getInt("confidence"));
        assertEquals(100, FalsePositiveVerifierPromptHandler.parseVerdict(
            "{\"verdict\":\"FALSE_POSITIVE\",\"confidence\":250,\"reason\":\"x\"}").getInt("confidence"));
    }

    @Test
    void longReasonIsTruncated() {
        StringBuilder longReason = new StringBuilder();
        for (int i = 0; i < 400; i++) longReason.append("word ");
        String reason = FalsePositiveVerifierPromptHandler.parseVerdict(
            "{\"verdict\":\"TRUE_POSITIVE\",\"confidence\":50,\"reason\":\"" + longReason + "\"}").getString("reason");
        assertEquals(FalsePositiveVerifierPromptHandler.MAX_REASON_WORDS, reason.split(" ").length);
        assertTrue(reason.endsWith("word..."), reason);
    }

    @Test
    void answerSomewhatOverTheAskedLengthIsKeptWhole() {
        // the model often writes a little over the word counts it is asked for; that must not be cut
        String evidence = repeatWords("evidence", FalsePositiveVerifierPromptHandler.EVIDENCE_WORDS + 20);
        String impact = repeatWords("impact", FalsePositiveVerifierPromptHandler.IMPACT_WORDS + 10);
        String reason = FalsePositiveVerifierPromptHandler.parseVerdict("{\"verdict\":\"FALSE_POSITIVE\",\"confidence\":70,"
            + "\"summary\":\"S\",\"evidence\":\"" + evidence + "\",\"impact\":\"" + impact + "\"}").getString("reason");
        assertEquals("S. Evidence: " + evidence + ". Why it is not a vulnerability: " + impact + ".", reason);
        assertFalse(reason.contains("..."), reason);
    }

    private static String repeatWords(String word, int count) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) sb.append(i == 0 ? "" : " ").append(word);
        return sb.toString();
    }

    @Test
    void reasonIsWrittenLikeAReviewFinding() {
        BasicDBObject tp = FalsePositiveVerifierPromptHandler.parseVerdict("{\"verdict\":\"TRUE_POSITIVE\",\"confidence\":90,"
            + "\"summary\":\"Unsigned JWT accepted by the server\",\"evidence\":\"A token with alg none and no signature got 200"
            + " with the user's profile, while the request without a token got 401\",\"impact\":\"Anyone can forge a token for any user.\"}");
        assertEquals("Unsigned JWT accepted by the server. Evidence: A token with alg none and no signature got 200 with the user's"
            + " profile, while the request without a token got 401. Impact: Anyone can forge a token for any user.", tp.getString("reason"));
        BasicDBObject fp = FalsePositiveVerifierPromptHandler.parseVerdict("{\"verdict\":\"FALSE_POSITIVE\",\"confidence\":85,"
            + "\"summary\":\"Request rejected\",\"evidence\":\"The replaced token got 401\",\"impact\":\"The server checks the token\"}");
        assertEquals("Request rejected. Evidence: The replaced token got 401. Why it is not a vulnerability: The server checks the token.",
            fp.getString("reason"));
    }

    @Test
    void longEvidenceIsCutAtASentenceEndAndKeepsTheImpact() {
        StringBuilder evidence = new StringBuilder();
        for (int i = 0; i < 40; i++) evidence.append("Sentence number ").append(i).append(" is here. ");
        String reason = FalsePositiveVerifierPromptHandler.parseVerdict("{\"verdict\":\"TRUE_POSITIVE\",\"confidence\":90,"
            + "\"summary\":\"S\",\"evidence\":\"" + evidence + "\",\"impact\":\"I\"}").getString("reason");
        String kept = reason.substring(reason.indexOf("Evidence: ") + 10, reason.indexOf(" Impact: "));
        assertTrue(kept.split(" ").length <= FalsePositiveVerifierPromptHandler.MAX_EVIDENCE_WORDS, reason);
        assertTrue(reason.endsWith(" is here. Impact: I."), "the evidence is cut at a sentence end, the impact is kept: " + reason);
    }

    @Test
    void aLabelTheModelWroteIsNotRepeated() {
        String fp = FalsePositiveVerifierPromptHandler.parseVerdict("{\"verdict\":\"FALSE_POSITIVE\",\"confidence\":80,"
            + "\"summary\":\"Condition had no effect\",\"evidence\":\"Evidence: every body returned 25 documents\","
            + "\"impact\":\"Not a vulnerability: the server ignores the replaced body\"}").getString("reason");
        assertEquals("Condition had no effect. Evidence: Every body returned 25 documents. Why it is not a vulnerability:"
            + " The server ignores the replaced body.", fp);
        String tp = FalsePositiveVerifierPromptHandler.parseVerdict("{\"verdict\":\"TRUE_POSITIVE\",\"confidence\":90,"
            + "\"summary\":\"S\",\"evidence\":\"E\",\"impact\":\"impact:  anyone can forge a token\"}").getString("reason");
        assertEquals("S. Evidence: E. Impact: Anyone can forge a token.", tp);
    }

    @Test
    void wordsThatOnlyStartLikeALabelAreKept() {
        assertEquals("Impact on users is limited", FalsePositiveVerifierPromptHandler.withoutLabel("Impact on users is limited"));
        assertEquals("Not a vulnerability as shown", FalsePositiveVerifierPromptHandler.withoutLabel("Not a vulnerability as shown"));
    }

    @Test
    void promptSetsTheStandardOfProof() throws Exception {
        String prompt = FalsePositiveVerifierPromptHandler.buildPrompt(JWT_ID, JWT_TEMPLATE, null,
            java.util.Collections.singletonList(testResultMessage("", 200, "{}")), null);
        assertTrue(prompt.contains("The verdict must follow from your evidence. Answer TRUE_POSITIVE only when it proves the weakness"), prompt);
        assertTrue(prompt.contains("reports an error, even with a success status, did not accept the input"), prompt);
        assertTrue(prompt.contains("Malformed or invalid input is a weakness only when the server acted on it"), prompt);
        assertFalse(prompt.contains("do not add doubts"), prompt);
        assertTrue(prompt.contains("a slow error response compared\n  with a fast successful one is not proof"), prompt);
    }

    @Test
    void promptAsksForAReviewerStyleAnswer() throws Exception {
        String prompt = FalsePositiveVerifierPromptHandler.buildPrompt(JWT_ID, JWT_TEMPLATE, null,
            java.util.Collections.singletonList(testResultMessage("", 200, "{}")), null);
        assertTrue(prompt.contains("\"summary\"") && prompt.contains("\"evidence\"") && prompt.contains("\"impact\""), prompt);
        assertTrue(prompt.contains("Never copy tokens, passwords, keys or personal data"), prompt);
    }

    @Test
    void garbageAndUnknownVerdictsAreErrors() {
        assertTrue(FalsePositiveVerifierPromptHandler.parseVerdict("I think it is fine").containsField("error"));
        assertTrue(FalsePositiveVerifierPromptHandler.parseVerdict("").containsField("error"));
        assertTrue(FalsePositiveVerifierPromptHandler.parseVerdict(null).containsField("error"));
        assertTrue(FalsePositiveVerifierPromptHandler.parseVerdict(
            "{\"verdict\":\"MAYBE\",\"confidence\":90}").containsField("error"));
    }

    private static String repeat(char c, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(c);
        return sb.toString();
    }

    private static String testResultMessage(String requestBody, int status, String responseBody) throws Exception {
        return new org.json.JSONObject()
            .put("request", new org.json.JSONObject().put("method", "GET").put("url", "https://api.example.com/users/42")
                .put("headers", "{\"authorization\":\"Bearer attacker\"}").put("body", requestBody))
            .put("response", new org.json.JSONObject().put("statusCode", status)
                .put("headers", "{\"content-type\":\"application/json\"}").put("body", responseBody))
            .toString();
    }

    private static String exchange(String url, String headers, int status, String responseHeaders, String body) throws Exception {
        return new org.json.JSONObject()
            .put("request", new org.json.JSONObject().put("method", "GET").put("url", url).put("headers", headers).put("body", ""))
            .put("response", new org.json.JSONObject().put("statusCode", status).put("headers", responseHeaders).put("body", body))
            .toString();
    }

    private static final String JWT_ID = "JWT_NONE_ALGO";
    private static final String JWT_TEMPLATE = "id: JWT_NONE_ALGO\ninfo:\n  name: JWT None Algorithm\n"
        + "  description: |\n    Since NONE Algorithm JWT is accepted by the server the attacker can tamper with the payload\n"
        + "    of JWT and access protected resources.\n"
        + "  details: long background text that is not sent\n"
        + "  category:\n    name: NO_AUTH\n    displayName: Broken User Authentication (BUA)\n  subCategory: JWT_NONE_ALGO\n"
        + "execute:\n  type: single\n  requests:\n  - req:\n      replace_auth_header: ${auth_context.none_algo_token}\n"
        + "validate:\n  response_code:\n    gte: 200\n    lt: 300\n  response_payload:\n    not_contains:\n    - Unauthorized\n";

    @Test
    void promptCarriesTheTestInfoButNotTheTemplate() throws Exception {
        String prompt = FalsePositiveVerifierPromptHandler.buildPrompt(JWT_ID, JWT_TEMPLATE, null,
            java.util.Collections.singletonList(testResultMessage("", 200, "{\"email\":\"victim@x.com\"}")), null);
        assertTrue(prompt.contains("Test: JWT None Algorithm (JWT_NONE_ALGO)\n"), prompt);
        assertTrue(prompt.contains("Category: Broken User Authentication (BUA)\n"), prompt);
        assertTrue(prompt.contains("What it checks: Since NONE Algorithm JWT is accepted by the server the attacker can tamper"
            + " with the payload of JWT and access protected resources.\n"), prompt);
        assertFalse(prompt.contains("replace_auth_header"), "the template's execute is not sent");
        assertFalse(prompt.contains("not_contains"), "the template's validate is not sent");
        assertFalse(prompt.contains("long background text"), "only the description is sent");
        assertFalse(prompt.contains("Facts computed"), prompt);
        assertFalse(prompt.contains("Proof rules"), prompt);
        assertTrue(prompt.contains("<<<EVIDENCE") && prompt.contains("EVIDENCE>>>"));
        assertTrue(prompt.contains("x-akto-ignore header to every request it sends; it is not part of the attack"));
        assertTrue(prompt.contains("Original request/response:\n(not available)"));
        assertTrue(prompt.indexOf("Test: ") < prompt.indexOf("\n<<<EVIDENCE\n"), "test info sits outside the untrusted evidence");
        assertTrue(prompt.contains("\"verdict\": \"TRUE_POSITIVE\" | \"FALSE_POSITIVE\", \"confidence\": <0-100>"), prompt);
        assertTrue(prompt.indexOf("{\"evidence\"") < prompt.indexOf("\"verdict\":"), "the evidence is written before the verdict");
    }

    @Test
    void credentialsAreSentWholeSoTamperedTokensAreVisible() throws Exception {
        String signed = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ1c2VyQHguY29tIn0." + repeat('s', 300);
        String unsigned = "eyJhbGciOiJub25lIn0.eyJzdWIiOiJ1c2VyQHguY29tIn0.";
        String original = exchange("https://x.io/me", "{\"authorization\":\"Bearer " + signed + "\",\"blink-authorization\":\"" + signed + "\"}",
            200, "{}", "{\"email\":\"user@x.com\"}");
        String attack = exchange("https://x.io/me", "{\"authorization\":\"Bearer " + unsigned + "\",\"blink-authorization\":\"" + unsigned
            + "\",\"x-akto-ignore\":\"0\"}", 200, "{}", "{\"email\":\"user@x.com\"}");
        String prompt = FalsePositiveVerifierPromptHandler.buildPrompt(JWT_ID, JWT_TEMPLATE, original, java.util.Collections.singletonList(attack), null);
        assertTrue(prompt.contains("Bearer " + signed), "the original token is whole");
        assertTrue(prompt.contains("\"authorization\":\"Bearer " + unsigned + "\""), prompt);
        assertTrue(prompt.contains("\"blink-authorization\":\"" + unsigned + "\""), prompt);
    }

    @Test
    void missingTemplateFallsBackToTheTestId() {
        String prompt = FalsePositiveVerifierPromptHandler.buildPrompt("CUSTOM_TEST", null, null, java.util.Collections.emptyList(), null);
        assertTrue(prompt.contains("Test: CUSTOM_TEST\n"), prompt);
        assertFalse(prompt.contains("Category:"), prompt);
        assertTrue(prompt.contains("Attack request/response:\n(not available)"), prompt);
        assertTrue(FalsePositiveVerifierPromptHandler.buildPrompt(null, "not: [valid", null, null, null).contains("Test: (not available)"));
    }

    @Test
    void longDescriptionIsCut() {
        String template = "info:\n  name: X\n  description: \"" + repeat('d', 1000) + "\"\n";
        String info = FalsePositiveVerifierPromptHandler.testInfo("X", template);
        assertTrue(info.contains("What it checks: " + repeat('d', FalsePositiveVerifierPromptHandler.MAX_DESCRIPTION_CHARS) + "...\n"), info);
    }

    @Test
    void requiredCallbackIsStatedButNotOneInsideAnOr() {
        String required = "info:\n  name: SSRF\nvalidate:\n  and:\n  - response_code:\n      gte: 200\n  - ssrf_url_hit: true\n";
        String optional = "info:\n  name: SSRF\nvalidate:\n  or:\n  - response_payload:\n      contains_either: [ami-id]\n  - ssrf_url_hit: true\n";
        assertTrue(FalsePositiveVerifierPromptHandler.testInfo("SSRF", required).contains("received an out-of-band callback"));
        assertFalse(FalsePositiveVerifierPromptHandler.testInfo("SSRF", optional).contains("callback"));
        assertFalse(FalsePositiveVerifierPromptHandler.testInfo(JWT_ID, JWT_TEMPLATE).contains("callback"));
    }

    @Test
    void largeRequestDoesNotPushResponseOut() throws Exception {
        String formatted = FalsePositiveVerifierPromptHandler.formatExchange(
            testResultMessage(repeat('r', 20000), 200, "{\"email\":\"victim@x.com\"}"));
        assertTrue(formatted.contains("REQUEST:\nGET https://api.example.com/users/42"));
        assertTrue(formatted.contains("RESPONSE:\nStatus: 200"));
        assertTrue(formatted.contains("victim@x.com"));
        assertTrue(formatted.contains(" chars truncated]..."), formatted.substring(0, 200));
        assertTrue(formatted.length() < FalsePositiveVerifierPromptHandler.MAX_REQUEST_CHARS
            + FalsePositiveVerifierPromptHandler.MAX_RESPONSE_CHARS + 200);
    }

    @Test
    void longResponseKeepsItsEndWhereAStreamedAnswerFinishes() throws Exception {
        String stream = "event: status\n" + repeat('s', 60000) + "\ndata: {\"content\":\"final model answer\"}";
        String formatted = FalsePositiveVerifierPromptHandler.formatExchange(testResultMessage("{}", 200, stream));
        assertTrue(formatted.contains("event: status"), "the start is kept");
        assertTrue(formatted.contains("final model answer"), "the end is kept");
        String response = formatted.substring(formatted.indexOf("RESPONSE:"));
        assertTrue(response.length() < FalsePositiveVerifierPromptHandler.MAX_RESPONSE_CHARS + 100);
    }

    @Test
    void sampleDataFormatIsUnderstood() throws Exception {
        String original = new org.json.JSONObject().put("method", "GET").put("path", "/users/42")
            .put("requestHeaders", "{\"authorization\":\"Bearer owner\"}").put("requestPayload", "")
            .put("statusCode", "200").put("responseHeaders", "{\"x-trace\":\"1\"}")
            .put("responsePayload", "{\"email\":\"owner@x.com\"}").toString();
        String formatted = FalsePositiveVerifierPromptHandler.formatExchange(original);
        assertTrue(formatted.contains("REQUEST:\nGET /users/42"));
        assertTrue(formatted.contains("Bearer owner"));
        assertTrue(formatted.contains("Status: 200"));
        assertTrue(formatted.contains("x-trace"), "response headers are kept");
        assertTrue(formatted.contains("owner@x.com"));
    }

    @Test
    void nonJsonMessageFallsBackToRawText() {
        assertEquals("plain text", FalsePositiveVerifierPromptHandler.formatExchange("plain text"));
        assertEquals("(not available)", FalsePositiveVerifierPromptHandler.formatExchange(null));
    }

    @Test
    void everyAttemptIsNumbered() throws Exception {
        String prompt = FalsePositiveVerifierPromptHandler.buildPrompt(JWT_ID, JWT_TEMPLATE, null, java.util.Arrays.asList(
            testResultMessage("", 200, "{\"a\":1}"), testResultMessage("", 200, "{\"b\":2}")), null);
        assertTrue(prompt.contains("Attack attempt 1 of 2 (flagged vulnerable):"));
        assertTrue(prompt.contains("Attack attempt 2 of 2 (flagged vulnerable):"));
    }

    @Test
    void attemptsWithTheSameResponseAreNotRepeated() throws Exception {
        String original = exchange("https://x.io/a", "{}", 200, "{}", "{\"lang\":\"en\"}");
        java.util.List<String> attempts = java.util.Arrays.asList(
            exchange("https://x.io/a?f=../etc/passwd", "{}", 200, "{}", "{\"lang\":\"en\",\"at\":\"2026-09-16T09:25:07Z\"}"),
            exchange("https://x.io/a?f=../../etc/passwd", "{}", 200, "{}", "{\"lang\":\"en\",\"at\":\"2026-09-16T09:25:09Z\"}"),
            exchange("https://x.io/a?f=/etc/hosts", "{}", 500, "{}", "{\"error\":\"x\"}"));
        String prompt = FalsePositiveVerifierPromptHandler.buildPrompt("LFI_X", null, original, attempts, null);
        assertTrue(prompt.contains("Attack attempt 1 of 3"), prompt);
        assertFalse(prompt.contains("Attack attempt 2 of 3"), "same status and body (timestamps ignored) as attempt 1");
        assertTrue(prompt.contains("Attack attempt 3 of 3"), prompt);
        assertTrue(prompt.contains("1 more flagged attempt got the same status and body"), prompt);
    }

    @Test
    void onlyTrueOrFalsePositiveIsAccepted() {
        BasicDBObject r = FalsePositiveVerifierPromptHandler.parseVerdict(
            "{\"verdict\":\"cannot verify\",\"confidence\":40,\"reason\":\"Callback not shown\"}");
        assertTrue(r.containsField("error"), "a third verdict is not accepted");
    }

    @Test
    void passiveTestIsReadFromTheExecuteType() {
        assertTrue(FalsePositiveVerifierPromptHandler.isPassiveTest("execute:\n  type: passive\n"));
        assertTrue(FalsePositiveVerifierPromptHandler.isPassiveTest("execute:\n  type: \"Passive\"\n"));
        assertFalse(FalsePositiveVerifierPromptHandler.isPassiveTest("execute:\n  type: single\n"));
        assertFalse(FalsePositiveVerifierPromptHandler.isPassiveTest("info:\n  details: |\n    type: passive\nexecute:\n  type: single\n"),
            "only execute.type counts, not text elsewhere");
        assertFalse(FalsePositiveVerifierPromptHandler.isPassiveTest(null));
        assertFalse(FalsePositiveVerifierPromptHandler.isPassiveTest("not: [valid"));
    }

    // --- multi-step tests ---

    private static String timed(String exchange, int responseTime) throws Exception {
        return new org.json.JSONObject(exchange).put("responseTime", responseTime).toString();
    }

    private static final String NOSQLI_TEMPLATE = "id: TIME_BASED_NOSQLI\ninfo:\n  name: \"Time based NoSQL injection\"\n"
        + "  category:\n    name: INJECT\n"
        + "execute:\n  type: multiple\n  requests:\n    - req:\n        - add_header:\n            dummyKey: dummyVal\n"
        + "        - success: x2\n    - req:\n        - replace_body: '{\"$where\": \"sleep(4000)\"}'\n"
        + "validate:\n  compare_greater:\n    - ${x2.response.stats.median_response_time}\n    - 5001\n";

    @Test
    void everyStepIsShownWithItsValidateResult() throws Exception {
        String original = exchange("https://x.io/search", "{}", 200, "{}", "{\"hits\":[1]}");
        java.util.List<FalsePositiveVerifierPromptHandler.Step> steps = java.util.Arrays.asList(
            new FalsePositiveVerifierPromptHandler.Step("x1", original, java.util.Collections.singletonList(
                timed(exchange("https://x.io/search", "{}", 200, "{}", "{\"hits\":[1]}"), 210)), true, ""),
            new FalsePositiveVerifierPromptHandler.Step("x2", original, java.util.Collections.singletonList(
                timed(exchange("https://x.io/search", "{}", 200, "{}", "{\"hits\":[1]}"), 5400)), false, "response_code eq 429 failed"));
        String prompt = FalsePositiveVerifierPromptHandler.buildStepsPrompt("TIME_BASED_NOSQLI", NOSQLI_TEMPLATE, steps);
        assertTrue(prompt.contains("Test: Time based NoSQL injection (TIME_BASED_NOSQLI)\nCategory: INJECT\n"), prompt);
        assertFalse(prompt.contains("compare_greater"), "the template is not sent");
        assertTrue(prompt.contains("several requests in steps (x1, x2, ...); judge them together."), prompt);
        assertTrue(prompt.contains("Step x1 (1 of 2, 1 request, step validate passed):"), prompt);
        assertTrue(prompt.contains("Step x2 (2 of 2, 1 request, step validate did not pass: response_code eq 429 failed):"), prompt);
        assertFalse(prompt.contains("got the same status and body"), "identical responses across steps are not folded");
        assertTrue(prompt.contains("Response time: 210 ms"), prompt);
        assertTrue(prompt.contains("Response time: 5400 ms"), prompt);
        assertTrue(prompt.indexOf("\n<<<EVIDENCE\n") < prompt.indexOf("Step x1 (")
            && prompt.indexOf("Step x2 (") < prompt.lastIndexOf("EVIDENCE>>>"), "steps sit inside the untrusted evidence block");
    }

    @Test
    void stepWithSeveralRequestsShowsTheLastAndItsTimes() throws Exception {
        String original = exchange("https://x.io/a", "{}", 200, "{}", "{}");
        java.util.List<String> messages = java.util.Arrays.asList(
            timed(exchange("https://x.io/a?p=1", "{}", 200, "{}", "{\"first\":1}"), 300),
            timed(exchange("https://x.io/a?p=2", "{}", 200, "{}", "{\"second\":1}"), 100),
            timed(exchange("https://x.io/a?p=3", "{}", 200, "{}", "{\"third\":1}"), 200),
            timed(exchange("https://x.io/a?p=4", "{}", 200, "{}", "{\"fourth\":1}"), 400));
        String prompt = FalsePositiveVerifierPromptHandler.buildStepsPrompt("T", NOSQLI_TEMPLATE, java.util.Collections.singletonList(
            new FalsePositiveVerifierPromptHandler.Step("x1", original, messages, true, null)));
        assertTrue(prompt.contains("Step x1 (1 of 1, last of 4 requests, step validate passed):"), prompt);
        assertTrue(prompt.contains("\"fourth\""), prompt);
        assertFalse(prompt.contains("\"first\""), "only the last request of a step is shown");
        assertTrue(prompt.contains("Response times of this step's 4 requests: median 250.0 ms, min 100 ms, max 400 ms"), prompt);
    }

    @Test
    void stepsBeyondTheCapAndStepsWithoutRequestsAreReported() throws Exception {
        String original = exchange("https://x.io/a", "{}", 200, "{}", "{}");
        java.util.List<FalsePositiveVerifierPromptHandler.Step> steps = new java.util.ArrayList<>();
        steps.add(new FalsePositiveVerifierPromptHandler.Step("x1", original, null, false, null));
        for (int i = 2; i <= FalsePositiveVerifierPromptHandler.MAX_STEPS + 2; i++) {
            steps.add(new FalsePositiveVerifierPromptHandler.Step("x" + i, original,
                java.util.Collections.singletonList(exchange("https://x.io/a", "{}", 200, "{}", "{}")), true, null));
        }
        String prompt = FalsePositiveVerifierPromptHandler.buildStepsPrompt("T", NOSQLI_TEMPLATE, steps);
        assertTrue(prompt.contains("Step x1 (1 of 8, step validate did not pass): no request was stored for this step"), prompt);
        assertTrue(prompt.contains("Step x6 (6 of 8,"), prompt);
        assertFalse(prompt.contains("Step x7 ("), prompt);
        assertTrue(prompt.contains("2 more steps not shown."), prompt);
        assertFalse(prompt.contains("Response time:") || prompt.contains("Response times of"), "no times stored, none reported");
    }

    @Test
    void attemptsNotFlaggedAreShownForComparison() throws Exception {
        String original = exchange("https://x.io/me", "{\"authorization\":\"Bearer t\"}", 200, "{}", "{\"id\":1}");
        String flagged = exchange("https://x.io/me", "{\"authorization\":\"Bearer forged\"}", 200, "{}", "{\"modified\":0}");
        String noToken = exchange("https://x.io/me", "{}", 401, "{}", "{\"error\":\"No Authorization header\"}");
        java.util.List<String> others = new java.util.ArrayList<>();
        others.add(noToken);
        others.add(exchange("https://x.io/me", "{}", 401, "{}", "{\"error\":\"No Authorization header\"}"));
        others.add(exchange("https://x.io/me", "{\"authorization\":\"Bearer x\"}", 200, "{}", "{\"modified\":0}"));
        for (int i = 0; i < 5; i++) others.add(exchange("https://x.io/me", "{}", 500 + i, "{}", "{}"));
        String prompt = FalsePositiveVerifierPromptHandler.buildPrompt(JWT_ID, JWT_TEMPLATE, original,
            java.util.Collections.singletonList(flagged), others);
        assertTrue(prompt.contains("Other attempt of this test, not flagged (for comparison):\nREQUEST:\nGET https://x.io/me\nRESPONSE:\nStatus: 401"), prompt);
        assertEquals(FalsePositiveVerifierPromptHandler.MAX_OTHER_ATTEMPTS, prompt.split("Other attempt of this test").length - 1,
            "same responses are shown once, and at most the cap");
        assertTrue(prompt.indexOf("Other attempt") < prompt.lastIndexOf("EVIDENCE>>>"), "comparison attempts sit inside the evidence block");
        assertFalse(FalsePositiveVerifierPromptHandler.buildPrompt(JWT_ID, JWT_TEMPLATE, original,
            java.util.Collections.singletonList(flagged), null).contains("Other attempt"));
    }

    @Test
    void responseTimeIsShownWithItsResponse() throws Exception {
        String timedAttempt = new org.json.JSONObject(exchange("https://x.io/a?ids[]=1", "{}", 400, "{}", "{}")).put("responseTime", 7315).toString();
        assertTrue(FalsePositiveVerifierPromptHandler.formatExchange(timedAttempt).endsWith("\nResponse time: 7315 ms"));
        assertFalse(FalsePositiveVerifierPromptHandler.formatExchange(exchange("https://x.io/a", "{}", 200, "{}", "{}")).contains("Response time"));
    }
}
