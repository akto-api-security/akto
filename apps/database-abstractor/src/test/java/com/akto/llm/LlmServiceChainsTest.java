package com.akto.llm;

import com.akto.dao.agents.LlmServiceConfigDao;
import com.akto.dto.agents.LlmServiceConfig;
import com.akto.dto.agents.Model;
import com.akto.dto.agents.ModelType;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class LlmServiceChainsTest {

    private final AtomicLong fakeClock = new AtomicLong(0);
    private Map<String, LlmServiceConfig> configs;

    @Before
    public void setUp() {
        LlmServiceChains.reset();
        configs = new HashMap<>();
        LlmServiceChains.loader = configs::get;
        LlmServiceChains.clock = fakeClock::get;
        LlmServiceChains.refresher = Runnable::run; // synchronous, so tests don't race the refresh
    }

    @After
    public void tearDown() {
        LlmServiceChains.reset();
        LlmServiceChains.loader = LlmServiceConfigDao.instance::findByService;
        LlmServiceChains.accountModelLoader = com.akto.dao.agents.AgentModelDao.instance::findByName;
        com.akto.dao.context.Context.accountId.remove();
        LlmServiceChains.clock = System::currentTimeMillis;
        LlmServiceChains.refresher = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "llm-chain-refresh");
            t.setDaemon(true);
            return t;
        });
    }

    private static Map<String, String> mapOf(String k1, String v1, String k2, String v2) {
        Map<String, String> m = new HashMap<>();
        m.put(k1, v1);
        m.put(k2, v2);
        return m;
    }

    @Test
    public void callReturnsFirstSuccessfulResult() throws Exception {
        String result = LlmServiceChains.call("svc-a", ModelTier.GPT_4O_MINI, target -> "hello");
        assertEquals("hello", result);
    }

    @Test
    public void callFallsBackWhenFirstEntryFails() throws Exception {
        Model anthropic = new Model("primary", ModelType.ANTHROPIC,
                mapOf(Model.PARAM_MODEL, "claude-haiku-5-5", Model.PARAM_API_KEY, "key"));
        configs.put("svc-b", new LlmServiceConfig("svc-b", Collections.singletonList(anthropic)));
        LlmServiceChains.chainFor("svc-b", ModelTier.GPT_4O_MINI); // force the synchronous refresh to pick up the config above

        final int[] calls = {0};
        String result = LlmServiceChains.call("svc-b", ModelTier.GPT_4O_MINI, target -> {
            calls[0]++;
            if (target.getType() == ModelType.ANTHROPIC) throw LlmCallException.provider("simulated provider failure");
            return "azure-fallback-response";
        });

        assertEquals("azure-fallback-response", result);
        assertEquals(2, calls[0]);
    }

    @Test
    public void breakerSkipsRecentlyFailedEntryExceptLast() throws Exception {
        Model anthropic = new Model("primary", ModelType.ANTHROPIC,
                mapOf(Model.PARAM_MODEL, "claude-haiku-5-5", Model.PARAM_API_KEY, "key"));
        configs.put("svc-c", new LlmServiceConfig("svc-c", Collections.singletonList(anthropic)));
        LlmServiceChains.chainFor("svc-c", ModelTier.GPT_4O_MINI);

        // first call: anthropic fails (provider-level), falls back to azure
        LlmServiceChains.call("svc-c", ModelTier.GPT_4O_MINI, target -> {
            if (target.getType() == ModelType.ANTHROPIC) throw LlmCallException.provider("down");
            return "azure-ok";
        });

        // second call within the skip window: anthropic should be skipped entirely (not invoked)
        final boolean[] anthropicInvoked = {false};
        String result = LlmServiceChains.call("svc-c", ModelTier.GPT_4O_MINI, target -> {
            if (target.getType() == ModelType.ANTHROPIC) {
                anthropicInvoked[0] = true;
                throw LlmCallException.provider("down");
            }
            return "azure-ok-again";
        });

        assertEquals("azure-ok-again", result);
        assertTrue("anthropic is not the last entry, so it should have been skipped by the breaker", !anthropicInvoked[0]);

        // advance the clock past SKIP_MS: the breaker resets, anthropic is tried again
        fakeClock.addAndGet(LlmServiceChains.SKIP_MS + 1);
        final boolean[] anthropicInvokedAgain = {false};
        LlmServiceChains.call("svc-c", ModelTier.GPT_4O_MINI, target -> {
            if (target.getType() == ModelType.ANTHROPIC) {
                anthropicInvokedAgain[0] = true;
                throw LlmCallException.provider("down");
            }
            return "azure-ok-yet-again";
        });
        assertTrue(anthropicInvokedAgain[0]);
    }

    @Test
    public void callReturnsNullWhenLastEntryHasNoUsableAnswer() throws Exception {
        String result = LlmServiceChains.call("svc-d", ModelTier.GPT_4O_MINI, target -> null);
        assertNull(result);
    }

    @Test
    public void callRethrowsLastExceptionWhenNothingSucceeds() {
        try {
            LlmServiceChains.call("svc-e", ModelTier.GPT_4O_MINI, target -> {
                throw LlmCallException.provider("always fails");
            });
            fail("expected exception to propagate");
        } catch (Exception e) {
            assertTrue(e instanceof LlmCallException);
        }
    }

    @Test
    public void chainForDefaultsToHandlerTierWhenNothingConfigured() {
        List<Model> chain = LlmServiceChains.chainFor("svc-f", ModelTier.GPT_4O_MINI);
        assertEquals(1, chain.size());
        assertEquals(ModelTier.GPT_4O_MINI, LlmServiceChains.tierOf(chain.get(0)));
    }

    @Test
    public void modelId_isProviderAndModel_notTheDisplayName() {
        Map<String, String> anthropic = new HashMap<>();
        anthropic.put(Model.PARAM_MODEL, "claude-haiku-5-5");
        anthropic.put(Model.PARAM_API_KEY, "secret");
        assertEquals("ANTHROPIC:claude-haiku-5-5", LlmServiceChains.modelId(new Model("Haiku", ModelType.ANTHROPIC, anthropic)));
        assertEquals("ANTHROPIC:claude-haiku-5-5", LlmServiceChains.modelId(new Model("renamed", ModelType.ANTHROPIC, anthropic)));
        assertEquals("AZURE_OPENAI:GPT_4O_MINI", LlmServiceChains.modelId(new Model("any", ModelType.AZURE_OPENAI,
                Collections.singletonMap(Model.PARAM_TIER, ModelTier.GPT_4O_MINI.name()))));
    }

    @Test
    public void primaryModelId_followsTheConfiguredChain() {
        assertEquals("AZURE_OPENAI:GPT_4O_MINI", LlmServiceChains.primaryModelId("svc-g", ModelTier.GPT_4O_MINI));

        Map<String, String> params = new HashMap<>();
        params.put(Model.PARAM_MODEL, "claude-haiku-5-5");
        params.put(Model.PARAM_API_KEY, "secret");
        LlmServiceConfig config = new LlmServiceConfig();
        config.setChain(Collections.singletonList(new Model("Haiku", ModelType.ANTHROPIC, params)));
        configs.put("svc-g", config);
        fakeClock.addAndGet(LlmServiceChains.CONFIG_TTL_MS); // the next lookup reloads the config

        assertEquals("ANTHROPIC:claude-haiku-5-5", LlmServiceChains.primaryModelId("svc-g", ModelTier.GPT_4O_MINI));
    }

    @Test
    public void parse_openAiEntryIsUsedAheadOfAnthropicThenAzureDefault() {
        Model anthropic = new Model("a", ModelType.ANTHROPIC,
                mapOf(Model.PARAM_MODEL, "claude-haiku-5-5", Model.PARAM_API_KEY, "key"));
        Model openai = new Model("o", ModelType.OPENAI,
                mapOf(Model.PARAM_MODEL, "gpt-5-mini", Model.PARAM_API_KEY, "key"));
        List<Model> chain = LlmServiceChains.parse("svc-o",
                new LlmServiceConfig("svc-o", java.util.Arrays.asList(anthropic, openai)),
                Collections.singletonList(new Model(ModelTier.GPT_4O_MINI.name(), ModelType.AZURE_OPENAI,
                        Collections.singletonMap(Model.PARAM_TIER, ModelTier.GPT_4O_MINI.name()))));

        assertEquals(2, chain.size());
        assertEquals(ModelType.OPENAI, chain.get(0).getType());
        assertEquals(ModelType.AZURE_OPENAI, chain.get(1).getType());
    }

    @Test
    public void parse_openAiEntryWithoutKeyIsIgnored() {
        Model openai = new Model("o", ModelType.OPENAI, Collections.singletonMap(Model.PARAM_MODEL, "gpt-5-mini"));
        List<Model> defaults = Collections.singletonList(new Model(ModelTier.GPT_4O_MINI.name(), ModelType.AZURE_OPENAI,
                Collections.singletonMap(Model.PARAM_TIER, ModelTier.GPT_4O_MINI.name())));
        assertEquals(defaults, LlmServiceChains.parse("svc-o",
                new LlmServiceConfig("svc-o", Collections.singletonList(openai)), defaults));
    }

    @Test
    public void firstConfigured_walksWholeChainForTheEntryCalledFirst() {
        Model badAnthropic = new Model("bad", ModelType.ANTHROPIC, Collections.singletonMap(Model.PARAM_MODEL, "claude-haiku-5-5"));
        Model anthropic = new Model("a", ModelType.ANTHROPIC,
                mapOf(Model.PARAM_MODEL, "claude-haiku-5-5", Model.PARAM_API_KEY, "key"));
        Model openai = new Model("o", ModelType.OPENAI,
                mapOf(Model.PARAM_MODEL, "gpt-5-mini", Model.PARAM_API_KEY, "key"));

        assertEquals("o", LlmServiceChains.firstConfigured("svc",
                new LlmServiceConfig("svc", java.util.Arrays.asList(badAnthropic, anthropic, openai))).getName());
        assertEquals("a", LlmServiceChains.firstConfigured("svc",
                new LlmServiceConfig("svc", java.util.Arrays.asList(badAnthropic, anthropic))).getName());
        assertNull(LlmServiceChains.firstConfigured("svc",
                new LlmServiceConfig("svc", Collections.singletonList(badAnthropic))));
        assertNull(LlmServiceChains.firstConfigured("svc", null));
    }

    @Test
    public void categoryOf_mapsServiceKeysToAgentModelCategories() {
        assertEquals("insights-analysis", LlmServiceChains.categoryOf("llm_response_v2"));
        assertEquals("insights-analysis", LlmServiceChains.categoryOf("agent-base-risk-score"));
        assertEquals("insights-analysis", LlmServiceChains.categoryOf("mini-testing-test-editor"));
        for (String s : new String[] {"endpoint-shield-settings-scan", "endpoint-shield-skill-validation",
                "ai-agent-shield-session-summary", "ai-agent-shield-schema-discovery",
                "endpoint-shield-mcp-metadata-validator"}) {
            assertEquals("guardrails", LlmServiceChains.categoryOf(s));
        }
        assertNull(LlmServiceChains.categoryOf("endpoint-shield-rule-evaluation"));
        assertNull(LlmServiceChains.categoryOf(null));
    }

    @Test
    public void accountCategoryModelGoesFirstThenAzureBackup_notTheConfiguredChain() throws Exception {
        Model own = new Model("guardrails", ModelType.OPENAI, mapOf(Model.PARAM_MODEL, "gpt-5-mini", Model.PARAM_API_KEY, "k"));
        Model akto = new Model("akto", ModelType.ANTHROPIC, mapOf(Model.PARAM_MODEL, "claude-haiku-5-5", Model.PARAM_API_KEY, "k"));
        configs.put("endpoint-shield-skill-validation",
                new LlmServiceConfig("endpoint-shield-skill-validation", Collections.singletonList(akto)));
        Map<String, Model> accountModels = new HashMap<>();
        accountModels.put("guardrails", own);
        LlmServiceChains.accountModelLoader = accountModels::get;
        com.akto.dao.context.Context.accountId.set(1000);

        java.util.List<String> tried = new java.util.ArrayList<>();
        String result = LlmServiceChains.call("endpoint-shield-skill-validation", ModelTier.GPT_4O_MINI, target -> {
            tried.add(target.getName() + ":" + LlmServiceChains.isAccountModel(target));
            if (target.getType() == ModelType.OPENAI) throw LlmCallException.provider("down");
            return "azure";
        });

        assertEquals("azure", result);
        assertEquals(java.util.Arrays.asList("guardrails:true", "GPT_4O_MINI:false"), tried);
    }

    @Test
    public void noAccountCategoryModel_usesServiceKeyChain() throws Exception {
        Model akto = new Model("akto", ModelType.ANTHROPIC, mapOf(Model.PARAM_MODEL, "claude-haiku-5-5", Model.PARAM_API_KEY, "k"));
        configs.put("llm_response_v2", new LlmServiceConfig("llm_response_v2", Collections.singletonList(akto)));
        Model unusable = new Model("insights-analysis", ModelType.OPENAI, Collections.singletonMap(Model.PARAM_MODEL, "gpt-5-mini"));
        LlmServiceChains.accountModelLoader = name -> "insights-analysis".equals(name) ? unusable : null;
        com.akto.dao.context.Context.accountId.set(1000);
        LlmServiceChains.chainFor("llm_response_v2", ModelTier.GPT_4O_MINI);

        String result = LlmServiceChains.call("llm_response_v2", ModelTier.GPT_4O_MINI, Model::getName);

        assertEquals("akto", result);
    }

    @Test
    public void firstCallForAService_usesItsConfiguredChain_notJustTheAzureDefault() throws Exception {
        Model gpt = new Model("gpt", ModelType.OPENAI, mapOf(Model.PARAM_MODEL, "gpt-5.4-nano", Model.PARAM_API_KEY, "k"));
        configs.put("svc-first", new LlmServiceConfig("svc-first", Collections.singletonList(gpt)));
        LlmServiceChains.refresher = r -> { }; // a background refresh would never run: the load must be inline

        String result = LlmServiceChains.call("svc-first", ModelTier.GPT_4O_MINI, Model::getName);

        assertEquals("gpt", result);
    }
}
