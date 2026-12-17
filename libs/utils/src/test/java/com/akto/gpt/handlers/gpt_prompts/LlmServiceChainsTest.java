package com.akto.gpt.handlers.gpt_prompts;

import com.akto.dao.context.Context;
import com.akto.dto.agents.LlmServiceConfig;
import com.akto.dto.agents.Model;
import com.akto.dto.agents.ModelType;
import com.akto.gpt.handlers.gpt_prompts.AzureOpenAIPromptHandler.ModelTier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import org.json.JSONObject;
import static org.junit.jupiter.api.Assertions.*;

class LlmServiceChainsTest {

    private static final String SVC = "insights-overview";
    private static final ModelTier NANO = ModelTier.GPT_5_NANO;

    private final AtomicLong now = new AtomicLong(1_000_000);
    private Function<String, LlmServiceConfig> originalLoader;

    @BeforeEach
    void setUp() throws Exception {
        originalLoader = LlmServiceChains.loader;
        LlmServiceChains.reset();
        LlmServiceChains.clock = now::get;
        LlmServiceChains.refresher = Runnable::run;
        LlmServiceChains.loader = s -> null;
        LlmServiceChains.accountModelLoader = name -> null;
    }

    @AfterEach
    void tearDown() throws Exception {
        LlmServiceChains.loader = originalLoader;
        LlmServiceChains.accountModelLoader = com.akto.dao.agents.AgentModelDao.instance::findByName;
        Context.accountId.remove();
        LlmServiceChains.clock = System::currentTimeMillis;
        LlmServiceChains.reset();
    }

    private static Model anthropic(String name, String model, String key) {
        Map<String, String> p = new HashMap<>();
        if (model != null) p.put(Model.PARAM_MODEL, model);
        if (key != null) p.put(Model.PARAM_API_KEY, key);
        return new Model(name, ModelType.ANTHROPIC, p);
    }

    private static Model azure(String name, String tier) {
        Map<String, String> p = new HashMap<>();
        if (tier != null) p.put(Model.PARAM_TIER, tier);
        return new Model(name, ModelType.AZURE_OPENAI, p);
    }

    private static List<String> labels(List<Model> chain) {
        List<String> out = new ArrayList<>();
        for (Model m : chain) out.add(LlmServiceChains.label(m));
        return out;
    }

    private void configure(String service, Model... chain) {
        LlmServiceChains.loader = s -> s.equals(service) ? new LlmServiceConfig(service, Arrays.asList(chain)) : null;
    }

    // --- config and defaults ---

    @Test
    void noConfigUsesCodeDefaults() throws Exception {
        assertEquals(Collections.singletonList("GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
    }

    @Test
    void configuredChainReplacesDefaultsInOrder() throws Exception {
        configure(SVC, anthropic("haiku", "claude-haiku-5-5", "k"), azure("nano", "GPT_5_NANO"), azure("mini", "GPT_4O_MINI"));
        assertEquals(Arrays.asList("haiku", "nano", "mini"), labels(LlmServiceChains.chainFor(SVC, NANO)));
    }

    @Test
    void unusableEntriesAreDroppedNotFatal() throws Exception {
        configure(SVC,
            anthropic("no-key", "claude-haiku-5-5", null),
            anthropic("no-model", null, "k"),
            azure("bad-tier", "GPT_9_MEGA"),
            azure("no-tier", null),
            new Model("openai", ModelType.OPENAI, new HashMap<>()),
            new Model("no-type", null, new HashMap<>()),
            null,
            azure("mini", "GPT_4O_MINI"));
        assertEquals(Arrays.asList("mini", "GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
    }

    @Test
    void allEntriesUnusableFallsBackToDefaults() throws Exception {
        configure(SVC, anthropic("no-key", "claude-haiku-5-5", null));
        assertEquals(Collections.singletonList("GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
    }

    @Test
    void loaderFailureKeepsDefaultsAndDoesNotThrow() throws Exception {
        LlmServiceChains.loader = s -> { throw new IllegalStateException("mongo down"); };
        assertEquals(Collections.singletonList("GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
    }

    @Test
    void loaderFailureAfterGoodConfigKeepsThePreviousChain() throws Exception {
        configure(SVC, anthropic("haiku", "claude-haiku-5-5", "k"));
        assertEquals(Arrays.asList("haiku", "GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
        LlmServiceChains.loader = s -> { throw new IllegalStateException("mongo down"); };
        now.addAndGet(LlmServiceChains.CONFIG_TTL_MS + 1);
        assertEquals(Arrays.asList("haiku", "GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
    }

    @Test
    void configIsCachedForTheTtlThenReloaded() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        LlmServiceChains.loader = s -> { loads.incrementAndGet(); return null; };
        LlmServiceChains.chainFor(SVC, NANO);
        LlmServiceChains.chainFor(SVC, NANO);
        assertEquals(1, loads.get());
        now.addAndGet(LlmServiceChains.CONFIG_TTL_MS - 1);
        LlmServiceChains.chainFor(SVC, NANO);
        assertEquals(1, loads.get());
        now.addAndGet(2);
        LlmServiceChains.chainFor(SVC, NANO);
        assertEquals(2, loads.get());
    }

    @Test
    void deletedConfigRevertsToDefaultsAfterTtl() throws Exception {
        configure(SVC, anthropic("haiku", "claude-haiku-5-5", "k"));
        LlmServiceChains.chainFor(SVC, NANO);
        LlmServiceChains.loader = s -> null;
        now.addAndGet(LlmServiceChains.CONFIG_TTL_MS + 1);
        assertEquals(Collections.singletonList("GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
    }

    @Test
    void firstCallLoadsTheConfigInlineInsteadOfRunningOnTheDefault() throws Exception {
        LlmServiceChains.refresher = r -> fail("the first load must not be left to the background");
        configure(SVC, anthropic("haiku", "claude-haiku-5-5", "k"));
        assertEquals(Arrays.asList("haiku", "GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
    }

    @Test
    void laterReloadsStayOffTheCallPath() throws Exception {
        configure(SVC, anthropic("haiku", "claude-haiku-5-5", "k"));
        LlmServiceChains.chainFor(SVC, NANO);
        List<Runnable> queued = new ArrayList<>();
        LlmServiceChains.refresher = queued::add;
        configure(SVC, anthropic("other", "claude-haiku-5-5", "k"));
        now.addAndGet(LlmServiceChains.CONFIG_TTL_MS + 1);

        assertEquals(Arrays.asList("haiku", "GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
        assertEquals(1, queued.size());
        LlmServiceChains.chainFor(SVC, NANO); // reload still in flight: no second one queued
        assertEquals(1, queued.size());

        queued.get(0).run();
        assertEquals(Arrays.asList("other", "GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
    }

    @Test
    void callsArrivingTogetherShareOneLoadAndAllGetTheConfig() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        LlmServiceChains.loader = s -> {
            loads.incrementAndGet();
            try {
                Thread.sleep(150);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new LlmServiceConfig(s, Collections.singletonList(anthropic("haiku", "claude-haiku-5-5", "k")));
        };
        List<String> firstEntries = Collections.synchronizedList(new ArrayList<>());
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Thread t = new Thread(() -> firstEntries.add(labels(LlmServiceChains.chainFor(SVC, NANO)).get(0)));
            threads.add(t);
            t.start();
        }
        for (Thread t : threads) t.join(10_000);
        assertEquals(Collections.nCopies(5, "haiku"), firstEntries);
        assertEquals(1, loads.get());
    }

    // --- fallback ---

    @Test
    void firstSuccessWinsAndLaterTargetsAreNotCalled() throws Exception {
        configure(SVC, anthropic("a", "m", "k"), azure("b", "GPT_5_NANO"), azure("c", "GPT_4O_MINI"));
        List<String> called = new ArrayList<>();
        String result = LlmServiceChains.call(SVC, NANO, t -> { called.add(t.getName()); return "ok-" + t.getName(); });
        assertEquals("ok-a", result);
        assertEquals(Collections.singletonList("a"), called);
    }

    @Test
    void failureOrEmptyFallsThroughInOrder() throws Exception {
        configure(SVC, anthropic("a", "m", "k"), azure("b", "GPT_5_NANO"), azure("c", "GPT_4O_MINI"));
        List<String> called = new ArrayList<>();
        String result = LlmServiceChains.call(SVC, NANO, t -> {
            called.add(t.getName());
            if (t.getName().equals("a")) throw LlmCallException.provider("HTTP 529");
            if (t.getName().equals("b")) return "  ";
            return "from-c";
        });
        assertEquals("from-c", result);
        assertEquals(Arrays.asList("a", "b", "c"), called);
    }

    @Test
    void nullResultAndPlainExceptionsAlsoFallThrough() throws Exception {
        configure(SVC, azure("a", "GPT_5_NANO"), azure("b", "GPT_4O_MINI"), anthropic("c", "m", "k"));
        String result = LlmServiceChains.call(SVC, NANO, t -> {
            if (t.getName().equals("a")) return null;
            if (t.getName().equals("b")) throw new java.io.IOException("timeout");
            return "from-c";
        });
        assertEquals("from-c", result);
    }

    @Test
    void everyTargetThrowingRethrowsTheLastExceptionLikeAPlainCall() {
        configure(SVC, anthropic("a", "m", "k"), azure("b", "GPT_5_NANO"));
        LlmCallException thrown = assertThrows(LlmCallException.class, () -> LlmServiceChains.call(SVC, NANO, t -> {
            throw LlmCallException.provider("down-" + t.getName());
        }));
        assertEquals("down-b", thrown.getMessage()); // the last attempted entry wins
    }

    @Test
    void everyTargetReturningNothingYieldsNull() throws Exception {
        assertNull(LlmServiceChains.call(SVC, NANO, t -> null));
        assertNull(LlmServiceChains.call(SVC, NANO, t -> "   "));
    }

    @Test
    void anEarlierExceptionIsForgottenWhenTheLastAttemptJustReturnsNothing() throws Exception {
        configure(SVC, anthropic("a", "m", "k"));
        String result = LlmServiceChains.call(SVC, NANO, t -> {
            if (t.getName().equals("a")) throw LlmCallException.provider("HTTP 529");
            return null;
        });
        assertNull(result);
    }

    @Test
    void aServiceWithNoDefaultOverrideUsesJustTheHandlersOwnTier() {
        assertEquals(Collections.singletonList("GPT_4O_MINI"), labels(LlmServiceChains.chainFor("some-service", ModelTier.GPT_4O_MINI)));
        assertEquals(Collections.singletonList("GPT_5_NANO"), labels(LlmServiceChains.chainFor("other-service", ModelTier.GPT_5_NANO)));
    }

    // --- azure fallback is never configured away ---

    @Test
    void aConfiguredChainAlwaysEndsWithTheHandlersOwnEnvBasedTier() {
        configure(SVC, anthropic("haiku", "claude-haiku-5-5", "k"));
        assertEquals(Arrays.asList("haiku", "GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
    }

    @Test
    void listedAzureTiersKeepTheOperatorsOrderAndAreNotDuplicated() {
        configure(SVC, anthropic("haiku", "claude-haiku-5-5", "k"), azure("mini", "GPT_4O_MINI"));
        assertEquals(Arrays.asList("haiku", "mini", "GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
        LlmServiceChains.reset();
        configure(SVC, anthropic("haiku", "claude-haiku-5-5", "k"), azure("nano", "GPT_5_NANO"), azure("mini", "GPT_4O_MINI"));
        assertEquals(Arrays.asList("haiku", "nano", "mini"), labels(LlmServiceChains.chainFor(SVC, NANO)));
    }

    @Test
    void forAnOrdinaryServiceTheAppendedSafetyNetIsTheHandlersOwnTier() {
        configure("tool-capability", anthropic("haiku", "claude-haiku-5-5", "k"));
        assertEquals(Arrays.asList("haiku", "GPT_5_NANO"), labels(LlmServiceChains.chainFor("tool-capability", NANO)));
        LlmServiceChains.reset();
        configure("mcp-tool-maliciousness", anthropic("haiku", "claude-haiku-5-5", "k"));
        assertEquals(Arrays.asList("haiku", "GPT_4O_MINI"), labels(LlmServiceChains.chainFor("mcp-tool-maliciousness", ModelTier.GPT_4O_MINI)));
    }

    @Test
    void anAnthropicEntryWithoutAKeyIsDroppedAndAzureServesInstead() {
        configure(SVC, anthropic("haiku", "claude-haiku-5-5", null));
        assertEquals(Collections.singletonList("GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
        LlmServiceChains.reset();
        configure(SVC, anthropic("haiku", "claude-haiku-5-5", " "), azure("mini", "GPT_4O_MINI"));
        assertEquals(Arrays.asList("mini", "GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
    }

    // --- a provider failure skips the entry for a while ---

    private int callsTo(String name, int attempts) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        for (int i = 0; i < attempts; i++) {
            LlmServiceChains.call(SVC, NANO, t -> {
                if (t.getName().equals(name)) { calls.incrementAndGet(); throw LlmCallException.provider("HTTP 529"); }
                return "ok-" + t.getName();
            });
        }
        return calls.get();
    }

    @Test
    void aProviderFailureSkipsTheEntryForTheWindow() throws Exception {
        configure(SVC, anthropic("a", "m", "k"), azure("b", "GPT_5_NANO"));
        assertEquals(1, callsTo("a", 10));
    }

    @Test
    void theEntryIsTriedAgainOnlyAfterTheWindowAndFailingAgainSkipsItAgain() throws Exception {
        configure(SVC, anthropic("a", "m", "k"), azure("b", "GPT_5_NANO"));
        assertEquals(1, callsTo("a", 1));
        now.addAndGet(LlmServiceChains.SKIP_MS - 1);
        assertEquals(0, callsTo("a", 3));
        now.addAndGet(2);
        assertEquals(1, callsTo("a", 5)); // one retry, fails, skipped again
    }

    @Test
    void aProviderThatRecoversGetsTrafficBackAfterTheWindow() throws Exception {
        configure(SVC, anthropic("a", "m", "k"), azure("b", "GPT_5_NANO"));
        callsTo("a", 1);
        assertEquals("ok-b", LlmServiceChains.call(SVC, NANO, t -> "ok-" + t.getName()));
        now.addAndGet(LlmServiceChains.SKIP_MS + 1);
        assertEquals("ok-a", LlmServiceChains.call(SVC, NANO, t -> "ok-" + t.getName()));
    }

    @Test
    void perRequestFailuresFallBackButNeverSkipTheEntry() throws Exception {
        configure(SVC, anthropic("a", "m", "k"), azure("b", "GPT_5_NANO"));
        AtomicInteger aCalls = new AtomicInteger();
        for (int i = 0; i < 10; i++) {
            String result = LlmServiceChains.call(SVC, NANO, t -> {
                if (t.getName().equals("a")) { aCalls.incrementAndGet(); throw LlmCallException.request("stop_reason refusal"); }
                return "from-b";
            });
            assertEquals("from-b", result);
        }
        assertEquals(10, aCalls.get()); // 'a' is still tried every time
    }

    @Test
    void blankAnswerIsPerRequestButNoAnswerAtAllIsAProviderFailure() throws Exception {
        configure(SVC, anthropic("a", "m", "k"), azure("b", "GPT_5_NANO"));
        AtomicInteger blank = new AtomicInteger();
        for (int i = 0; i < 6; i++) {
            LlmServiceChains.call(SVC, NANO, t -> { if (t.getName().equals("a")) { blank.incrementAndGet(); return ""; } return "ok"; });
        }
        assertEquals(6, blank.get());

        LlmServiceChains.reset();
        AtomicInteger none = new AtomicInteger();
        for (int i = 0; i < 6; i++) {
            LlmServiceChains.call(SVC, NANO, t -> { if (t.getName().equals("a")) { none.incrementAndGet(); return null; } return "ok"; });
        }
        assertEquals(1, none.get());
    }

    @Test
    void plainExceptionsAreProviderFailures() throws Exception {
        configure(SVC, anthropic("a", "m", "k"), azure("b", "GPT_5_NANO"));
        AtomicInteger aCalls = new AtomicInteger();
        for (int i = 0; i < 10; i++) {
            LlmServiceChains.call(SVC, NANO, t -> {
                if (t.getName().equals("a")) { aCalls.incrementAndGet(); throw new java.io.IOException("timeout"); }
                return "ok";
            });
        }
        assertEquals(1, aCalls.get());
    }

    @Test
    void theLastEntryIsNeverSkippedEvenAfterItFails() {
        configure(SVC, anthropic("a", "m", "k"), azure("b", "GPT_5_NANO"));
        AtomicInteger bCalls = new AtomicInteger();
        for (int i = 0; i < 5; i++) {
            assertThrows(LlmCallException.class, () -> LlmServiceChains.call(SVC, NANO, t -> {
                if (t.getName().equals("b")) bCalls.incrementAndGet();
                throw LlmCallException.provider("down");
            }));
        }
        assertEquals(5, bCalls.get());
    }

    @Test
    void skipWindowsAreIsolatedPerService() throws Exception {
        Model shared = anthropic("a", "m", "k");
        LlmServiceChains.loader = s -> new LlmServiceConfig(s, Arrays.asList(shared, azure("b", "GPT_5_NANO")));
        LlmServiceChains.call("svc-one", NANO, t -> { if (t.getName().equals("a")) throw LlmCallException.provider("x"); return "ok"; });
        AtomicInteger tried = new AtomicInteger();
        LlmServiceChains.call("svc-two", NANO, t -> { if (t.getName().equals("a")) tried.incrementAndGet(); return "ok"; });
        assertEquals(1, tried.get());
    }

    // --- account's own model (agent_models[category]) ---

    private static Model openai(String name, String model, String key) {
        Map<String, String> p = new HashMap<>();
        p.put(Model.PARAM_MODEL, model);
        if (key != null) p.put(Model.PARAM_API_KEY, key);
        return new Model(name, ModelType.OPENAI, p);
    }

    @Test
    void accountModelFailureGoesStraightToAzureNotTheConfiguredChain() throws Exception {
        configure(SVC, anthropic("haiku", "claude-haiku-5-5", "k"));
        LlmServiceChains.accountModelLoader = name -> "insights-analysis".equals(name) ? openai(name, "gpt-5-codex", "k") : null;
        Context.accountId.set(1000);
        List<String> tried = new ArrayList<>();
        String out = LlmServiceChains.call(SVC, NANO, t -> { tried.add(LlmServiceChains.label(t)); return null; });
        assertNull(out);
        assertEquals(Arrays.asList("insights-analysis", "GPT_5_NANO"), tried);
    }

    @Test
    void accountModelAnswersWithoutTouchingTheChain() throws Exception {
        configure(SVC, anthropic("haiku", "claude-haiku-5-5", "k"));
        LlmServiceChains.accountModelLoader = name -> openai(name, "gpt-5-codex", "k");
        Context.accountId.set(1000);
        assertEquals("ok", LlmServiceChains.call(SVC, NANO, t -> t.getType() == ModelType.OPENAI ? "ok" : "wrong"));
    }

    @Test
    void noAccountOrUnusableAccountModelUsesTheConfiguredChain() throws Exception {
        configure(SVC, anthropic("haiku", "claude-haiku-5-5", "k"));
        LlmServiceChains.accountModelLoader = name -> openai(name, "gpt-5-codex", "k");
        assertEquals("haiku", LlmServiceChains.call(SVC, NANO, LlmServiceChains::label));

        Context.accountId.set(1000);
        LlmServiceChains.reset();
        // e.g. a Bedrock red-teaming model: the chain can't call it, so it is skipped
        LlmServiceChains.accountModelLoader = name -> new Model(name, ModelType.BEDROCK, new HashMap<>());
        assertEquals("haiku", LlmServiceChains.call(SVC, NANO, LlmServiceChains::label));
    }

    @Test
    void accountModelIsCachedPerAccountForTheTtl() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        LlmServiceChains.accountModelLoader = name -> { loads.incrementAndGet(); return null; };
        LlmServiceChains.accountModelFor(1000, "guardrails");
        LlmServiceChains.accountModelFor(1000, "guardrails");
        assertEquals(1, loads.get());
        LlmServiceChains.accountModelFor(2000, "guardrails");
        assertEquals(2, loads.get());
        now.addAndGet(LlmServiceChains.CONFIG_TTL_MS + 1);
        LlmServiceChains.accountModelFor(1000, "guardrails");
        assertEquals(3, loads.get());
    }

    @Test
    void featureModelGoesAheadOfTheCategoryModel() throws Exception {
        Map<String, Model> saved = new HashMap<>();
        saved.put(LlmServices.CATEGORY_INSIGHTS_ANALYSIS, openai(LlmServices.CATEGORY_INSIGHTS_ANALYSIS, "gpt-5-mini", "k"));
        saved.put(LlmServices.FEATURE_INSIGHTS_NARRATIVES, anthropic(LlmServices.FEATURE_INSIGHTS_NARRATIVES, "claude-haiku-5-5", "k"));
        LlmServiceChains.accountModelLoader = saved::get;
        Context.accountId.set(1000);
        assertEquals(LlmServices.FEATURE_INSIGHTS_NARRATIVES, LlmServiceChains.call(SVC, NANO, Model::getName));
        // another feature of the same category stays on the category's model
        assertEquals(LlmServices.CATEGORY_INSIGHTS_ANALYSIS,
                LlmServiceChains.call(LlmServices.TEST_EDITOR, NANO, Model::getName));
    }

    @Test
    void everyFeatureServiceHasACategory() {
        for (String service : LlmServiceChains.FEATURE.keySet()) {
            assertNotNull(LlmServiceChains.CATEGORY.get(service), service);
        }
    }

    @Test
    void everyFeatureNameIsMappedAndNeverACategoryName() throws Exception {
        for (java.lang.reflect.Field f : LlmServices.class.getFields()) {
            String value = (String) f.get(null);
            if (f.getName().startsWith("CATEGORY_")) {
                assertFalse(LlmServiceChains.FEATURE.containsValue(value), f.getName());
            } else if (f.getName().startsWith("FEATURE_") && !LlmServices.FEATURE_GUARDRAILS_VALIDATION.equals(value)) {
                // guardrails-validation is read by agent-guard, not by a service here
                assertTrue(LlmServiceChains.FEATURE.containsValue(value), f.getName());
            }
        }
    }

    @Test
    void openAiInTheChainIsUsedInsteadOfAnthropic() throws Exception {
        configure(SVC, anthropic("haiku", "claude-haiku-5-5", "k"), openai("codex", "gpt-5-codex", "k"));
        assertEquals(Arrays.asList("codex", "GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
    }

    @Test
    void anthropicIsUsedWhenTheChainHasNoUsableOpenAi() throws Exception {
        configure(SVC, anthropic("haiku", "claude-haiku-5-5", "k"), openai("no-key", "gpt-5-codex", null));
        assertEquals(Arrays.asList("haiku", "GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
    }

    @Test
    void listedAzureTiersStayAsTheBackupAfterTheChosenProvider() throws Exception {
        configure(SVC, azure("mini", "GPT_4O_MINI"), anthropic("haiku", "claude-haiku-5-5", "k"), openai("codex", "gpt-5-codex", "k"));
        assertEquals(Arrays.asList("codex", "mini", "GPT_5_NANO"), labels(LlmServiceChains.chainFor(SVC, NANO)));
    }

    @Test
    void openAiChatCompletionsTextAndTruncation() throws Exception {
        assertEquals("hi", OpenAiClient.parseResponse(
                "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"hi\"}}]}"));
        assertThrows(LlmCallException.class, () -> OpenAiClient.parseResponse(
                "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"partial\"}}]}"));
        Model m = openai("m", "gpt-4o-mini", "k");
        JSONObject request = OpenAiClient.buildRequest(m, "p");
        assertEquals("user", request.getJSONArray("messages").getJSONObject(0).getString("role"));
        assertEquals("none", request.getString("reasoning_effort"));
        assertFalse(request.getBoolean("store"));
    }

    @Test
    void openAiHostComesFromTheEnvElseUsResidency() {
        String path = "/v1/chat/completions";
        assertEquals("https://us.api.openai.com" + path, OpenAiClient.defaultUrl(null));
        assertEquals("https://us.api.openai.com" + path, OpenAiClient.defaultUrl("  "));
        assertEquals("https://api.openai.com" + path, OpenAiClient.defaultUrl("api.openai.com"));
        assertEquals("https://api.openai.com" + path, OpenAiClient.defaultUrl("https://api.openai.com/"));
    }

    @Test
    void chatCompletionsUrlGetsHttpsWhenItHasNoScheme() {
        String url = "proxy.example.com/v1/chat/completions";
        assertEquals("https://" + url, Model.httpsUrl(url));
        assertEquals("https://" + url, Model.httpsUrl("  https://" + url + " "));
        assertEquals("HTTPS://" + url, Model.httpsUrl("HTTPS://" + url));
        assertNull(Model.httpsUrl("http://" + url));
        assertNull(Model.httpsUrl("ftp://" + url));
        assertNull(Model.httpsUrl(" "));
    }

    @Test
    void everyServiceKeyHasACategory() {
        for (java.lang.reflect.Field f : LlmServices.class.getFields()) {
            if (f.getName().startsWith("CATEGORY_") || f.getName().startsWith("FEATURE_")) continue;
            try {
                assertNotNull(LlmServiceChains.CATEGORY.get((String) f.get(null)), f.getName());
            } catch (IllegalAccessException e) {
                fail(e);
            }
        }
    }

    @Test
    void configuredOpenAiEntriesIgnoreAChatUrlFromTheConfig() throws Exception {
        Model codex = openai("codex", "gpt-5.4-nano", "k");
        codex.getParams().put(Model.PARAM_CHAT_COMPLETIONS_URL, "https://example.com/v1/chat/completions");
        configure(SVC, codex);
        Model used = LlmServiceChains.chainFor(SVC, NANO).get(0);
        assertNull(used.getParams().get(Model.PARAM_CHAT_COMPLETIONS_URL));
        assertEquals("k", used.readApiKey());
    }

    @Test
    public void firstConfigured_walksWholeChainForTheEntryCalledFirst() {
        Model badAnthropic = anthropic("bad", "claude-haiku-5-5", null);
        Model a = anthropic("a", "claude-haiku-5-5", "key");
        Model o = openai("o", "gpt-5-mini", "key");

        assertEquals("o", LlmServiceChains.firstConfigured("svc",
                new LlmServiceConfig("svc", java.util.Arrays.asList(badAnthropic, a, o))).getName());
        assertEquals("a", LlmServiceChains.firstConfigured("svc",
                new LlmServiceConfig("svc", java.util.Arrays.asList(badAnthropic, a))).getName());
        assertNull(LlmServiceChains.firstConfigured("svc",
                new LlmServiceConfig("svc", java.util.Collections.singletonList(badAnthropic))));
        assertNull(LlmServiceChains.firstConfigured("svc", null));
    }
}
