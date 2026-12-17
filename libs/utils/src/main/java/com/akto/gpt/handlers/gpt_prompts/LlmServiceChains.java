package com.akto.gpt.handlers.gpt_prompts;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.LongSupplier;

import com.akto.dao.agents.AgentModelDao;
import com.akto.dao.agents.LlmServiceConfigDao;
import com.akto.dao.context.Context;
import com.akto.dto.agents.LlmServiceConfig;
import com.akto.dto.agents.Model;
import com.akto.dto.agents.ModelType;
import com.akto.gpt.handlers.gpt_prompts.AzureOpenAIPromptHandler.ModelTier;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;

/**
 * Per-service ordered model chain: config from llm_service_config (cached, refreshed off the call
 * path) and a short skip window per entry after a provider failure. The default is the handler's own env-based Azure tier: it
 * is the whole chain when nothing is configured, and the last entry after a configured chain.
 */
public final class LlmServiceChains {

    interface Call {
        String run(Model target) throws Exception;
    }

    static final long CONFIG_TTL_MS = 60_000;
    static final long SKIP_MS = 30_000;

    private static final LoggerMaker logger = new LoggerMaker(LlmServiceChains.class, LogDb.DASHBOARD);

    static volatile Function<String, LlmServiceConfig> loader = LlmServiceConfigDao.instance::findByService;
    static volatile LongSupplier clock = System::currentTimeMillis;
    static volatile Executor refresher = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "llm-chain-refresh");
        t.setDaemon(true);
        return t;
    });

    // An account's own model for a category (agent_models, saved from the Agents page) goes first.
    static volatile Function<String, Model> accountModelLoader = AgentModelDao.instance::findByName;

    // Service key -> agent_models category name.
    static final Map<String, String> CATEGORY = new HashMap<>();
    static {
        CATEGORY.put(LlmServices.ASK_AKTO_TILES, LlmServices.CATEGORY_ASK_AKTO);
        for (String s : new String[] {LlmServices.INSIGHTS_OVERVIEW, LlmServices.ARGUS_INSIGHT_CARDS,
                LlmServices.ARGUS_ATTACK_FLOW, LlmServices.QUERY_TOPIC, LlmServices.AGENT_DOMAIN,
                LlmServices.TOOL_CAPABILITY, LlmServices.FALSE_POSITIVE_VERIFICATION,
                LlmServices.VULNERABILITY_ANALYSIS, LlmServices.TEST_EDITOR}) {
            CATEGORY.put(s, LlmServices.CATEGORY_INSIGHTS_ANALYSIS);
        }
        for (String s : new String[] {LlmServices.GUARDRAIL_COMPLIANCE, LlmServices.GUARDRAIL_SUGGESTION,
                LlmServices.AGENT_GUARD_LABELING, LlmServices.MCP_TOOL_MALICIOUSNESS,
                LlmServices.CONVERSATION_CONTINUITY}) {
            CATEGORY.put(s, LlmServices.CATEGORY_GUARDRAILS);
        }
        CATEGORY.put(LlmServices.PROMPT_HARDENING, LlmServices.CATEGORY_RED_TEAMING);
    }

    // Service key -> its feature's agent_models name; the feature's model goes ahead of the category's.
    static final Map<String, String> FEATURE = new HashMap<>();
    static {
        FEATURE.put(LlmServices.ASK_AKTO_TILES, LlmServices.FEATURE_ASK_AKTO_SUGGESTIONS);
        for (String s : new String[] {LlmServices.INSIGHTS_OVERVIEW, LlmServices.ARGUS_INSIGHT_CARDS,
                LlmServices.ARGUS_ATTACK_FLOW}) {
            FEATURE.put(s, LlmServices.FEATURE_INSIGHTS_NARRATIVES);
        }
        for (String s : new String[] {LlmServices.QUERY_TOPIC, LlmServices.AGENT_DOMAIN, LlmServices.TOOL_CAPABILITY}) {
            FEATURE.put(s, LlmServices.FEATURE_ACTIVITY_SUMMARIES);
        }
        FEATURE.put(LlmServices.TEST_EDITOR, LlmServices.FEATURE_TEST_EDITOR);
        FEATURE.put(LlmServices.VULNERABILITY_ANALYSIS, LlmServices.FEATURE_VULNERABILITY_ANALYSIS);
        FEATURE.put(LlmServices.GUARDRAIL_COMPLIANCE, LlmServices.FEATURE_GUARDRAIL_SUGGESTIONS);
        FEATURE.put(LlmServices.GUARDRAIL_SUGGESTION, LlmServices.FEATURE_GUARDRAIL_SUGGESTIONS);
        FEATURE.put(LlmServices.AGENT_GUARD_LABELING, LlmServices.FEATURE_AGENT_GUARD_LABELLING);
        FEATURE.put(LlmServices.MCP_TOOL_MALICIOUSNESS, LlmServices.FEATURE_MCP_TOOL_MALICIOUSNESS);
        FEATURE.put(LlmServices.CONVERSATION_CONTINUITY, LlmServices.FEATURE_CONVERSATION_CONTINUITY);
        FEATURE.put(LlmServices.PROMPT_HARDENING, LlmServices.FEATURE_PROMPT_HARDENING);
    }

    private static final Map<String, Entry> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, AccountModel> ACCOUNT_MODELS = new ConcurrentHashMap<>();
    private static final Map<String, Breaker> BREAKERS = new ConcurrentHashMap<>();

    private LlmServiceChains() {}

    // Returns null when the last attempt got no usable answer; rethrows when it threw, so a chain
    // with nothing configured fails exactly like a plain Azure call.
    static String call(String service, ModelTier handlerTier, Call call) throws Exception {
        logger.info("llm chain " + service + ": called");
        Integer accountId = Context.accountId.get();
        String category = CATEGORY.get(service);
        Model accountModel = accountModelFor(accountId, FEATURE.get(service));
        if (accountModel == null) accountModel = accountModelFor(accountId, category);
        // Account's feature model, else its category's (agent_models), else Akto's chain; Azure tier is the backup.
        List<Model> chain;
        String source;
        if (accountModel != null) {
            chain = new ArrayList<>(defaults(handlerTier));
            chain.add(0, accountModel);
            source = "agent_models";
        } else {
            chain = chainFor(service, handlerTier);
            source = "llm_service_config";
        }
        int last = chain.size() - 1;
        Exception lastException = null;
        for (int i = 0; i <= last; i++) {
            Model target = chain.get(i);
            boolean own = target == accountModel;
            // an account's own model only affects that account's skip window
            String breakerKey = service + "|" + (own ? accountId + ":" : "") + label(target);
            Breaker breaker = BREAKERS.computeIfAbsent(breakerKey, k -> new Breaker());
            // a failed entry is skipped for a while, but the last one is always tried
            if (i < last && breaker.skipUntil > clock.getAsLong()) continue;
            logger.info("llm chain " + service + ": trying " + label(target));
            lastException = null;
            String failure;
            boolean perRequest = false;
            try {
                String result = call.run(target);
                if (result != null && !result.trim().isEmpty()) {
                    breaker.skipUntil = 0;
                    logger.info("llm usage account=" + accountId + " service=" + service + " category=" + category
                            + (own ? " agent_model=" + accountModel.getName() : "")
                            + " provider=" + target.getType() + " model=" + modelOf(target)
                            + " source=" + (!own && target.getType() == ModelType.AZURE_OPENAI ? "azure_backup" : source));
                    return result;
                }
                // null = the call itself failed; blank = it answered with nothing (e.g. truncated)
                failure = result == null ? "no response" : "empty content";
                perRequest = result != null;
            } catch (LlmCallException e) {
                failure = e.getMessage();
                perRequest = e.perRequest;
                lastException = e;
            } catch (Exception e) {
                failure = e.toString();
                lastException = e;
            }
            if (!perRequest) breaker.skipUntil = clock.getAsLong() + SKIP_MS;
            logger.warn("llm chain " + service + ": " + label(target) + " failed (" + failure + ")"
                    + (i < last ? ", falling back" : ""));
        }
        if (lastException != null) throw lastException;
        return null;
    }

    // Cached per account and name for CONFIG_TTL_MS; null when the account has none we can call.
    static Model accountModelFor(Integer accountId, String category) {
        if (accountId == null || category == null) return null;
        String key = accountId + "|" + category;
        AccountModel cached = ACCOUNT_MODELS.get(key);
        long now = clock.getAsLong();
        if (cached != null && now - cached.loadedAt < CONFIG_TTL_MS) return cached.model;
        Model model = null;
        try {
            model = accountModelLoader.apply(category);
            if (model != null && !usable(category, model)) model = null;
        } catch (Exception e) {
            logger.warn("llm chain: agent model load failed for " + key + ": " + e);
            if (cached != null) model = cached.model;
        }
        ACCOUNT_MODELS.put(key, new AccountModel(model, now));
        return model;
    }

    static List<Model> chainFor(String service, ModelTier handlerTier) {
        // The first request for a service in this process loads its config inline (concurrent first
        // requests wait for the same load); otherwise it would run on the default chain.
        Entry entry = CACHE.computeIfAbsent(service, s -> {
            Entry loaded = new Entry(defaults(handlerTier));
            refresh(service, loaded);
            return loaded;
        });
        if (clock.getAsLong() - entry.loadedAt >= CONFIG_TTL_MS && entry.loading.compareAndSet(false, true)) {
            try {
                refresher.execute(() -> refresh(service, entry));
            } catch (RuntimeException e) {
                entry.loading.set(false);
            }
        }
        return entry.chain;
    }

    // Only one provider of the configured chain is used: its OPENAI entries if it has any, else its
    // ANTHROPIC entries; then its Azure entries and the handler's own Azure tier as the backup.
    static List<Model> parse(String service, LlmServiceConfig config, List<Model> defaults) {
        List<Model> usable = new ArrayList<>();
        if (config != null && config.getChain() != null) {
            for (Model model : config.getChain()) {
                if (usable(service, model)) usable.add(withoutChatUrl(model));
            }
        }
        if (usable.isEmpty()) return defaults;
        ModelType preferred = ModelType.ANTHROPIC;
        for (Model model : usable) {
            if (model.getType() == ModelType.OPENAI) preferred = ModelType.OPENAI;
        }
        List<Model> chain = new ArrayList<>();
        for (Model model : usable) {
            if (model.getType() == preferred) chain.add(model);
        }
        for (Model model : usable) {
            if (model.getType() == ModelType.AZURE_OPENAI) chain.add(model);
        }
        Set<ModelTier> listed = new HashSet<>();
        for (Model model : chain) {
            if (model.getType() == ModelType.AZURE_OPENAI) listed.add(tierOf(model));
        }
        for (Model model : defaults) {
            if (!listed.contains(tierOf(model))) chain.add(model);
        }
        return chain;
    }

    // Akto's own OpenAI entries always use the client's hardcoded URL, never one from the config.
    private static Model withoutChatUrl(Model model) {
        if (!model.getParams().containsKey(Model.PARAM_CHAT_COMPLETIONS_URL)) return model;
        Map<String, String> params = new HashMap<>(model.getParams());
        params.remove(Model.PARAM_CHAT_COMPLETIONS_URL);
        return new Model(model.getName(), model.getType(), params);
    }

    /**
     * Walks the whole configured chain the same way the handlers do (usable entries only; OPENAI ahead
     * of ANTHROPIC, then Azure) and returns the entry tried first, or null when no entry is usable.
     * Never the env default: that is not part of the stored config.
     */
    public static Model firstConfigured(String service, LlmServiceConfig config) {
        List<Model> chain = parse(service, config, Collections.<Model>emptyList());
        return chain.isEmpty() ? null : chain.get(0);
    }

    static ModelTier tierOf(Model model) {
        try {
            return ModelTier.valueOf(model.getParams().get(Model.PARAM_TIER));
        } catch (Exception e) {
            return null;
        }
    }

    static void reset() {
        CACHE.clear();
        BREAKERS.clear();
        ACCOUNT_MODELS.clear();
    }

    private static void refresh(String service, Entry entry) {
        try {
            entry.chain = parse(service, loader.apply(service), entry.defaults);
            entry.failureLogged = false;
        } catch (Exception e) {
            if (!entry.failureLogged) {
                logger.warn("llm chain " + service + ": config load failed, keeping previous: " + e);
                entry.failureLogged = true;
            }
        } finally {
            entry.loadedAt = clock.getAsLong();
            entry.loading.set(false);
        }
    }

    private static boolean usable(String service, Model model) {
        boolean ok = false;
        if (model != null && model.getType() != null) {
            if (model.getType() == ModelType.ANTHROPIC || model.getType() == ModelType.OPENAI) {
                ok = notBlank(model.getModelName()) && notBlank(model.readApiKey());
            } else if (model.getType() == ModelType.AZURE_OPENAI) {
                ok = tierOf(model) != null;
            }
        }
        if (!ok) logger.warn("llm chain " + service + ": ignoring unusable entry " + (model == null ? null : label(model)));
        return ok;
    }

    // The env-based default every handler already has: its own tier.
    private static List<Model> defaults(ModelTier handlerTier) {
        return Collections.singletonList(azure(handlerTier));
    }

    private static Model azure(ModelTier tier) {
        return new Model(tier.name(), ModelType.AZURE_OPENAI, Collections.singletonMap(Model.PARAM_TIER, tier.name()));
    }

    static String label(Model model) {
        if (notBlank(model.getName())) return model.getName();
        return model.getType() + ":" + (notBlank(model.getModelName()) ? model.getModelName() : model.getParams());
    }

    private static String modelOf(Model model) {
        return model.getType() == ModelType.AZURE_OPENAI ? String.valueOf(tierOf(model)) : model.getModelName();
    }

    private static boolean notBlank(String s) {
        return s != null && !s.trim().isEmpty();
    }

    private static final class Entry {
        final List<Model> defaults;
        volatile List<Model> chain;
        volatile long loadedAt = Long.MIN_VALUE / 2;
        volatile boolean failureLogged;
        final AtomicBoolean loading = new AtomicBoolean();

        Entry(List<Model> defaults) {
            this.defaults = defaults;
            this.chain = defaults;
        }
    }

    private static final class AccountModel {
        final Model model;
        final long loadedAt;

        AccountModel(Model model, long loadedAt) {
            this.model = model;
            this.loadedAt = loadedAt;
        }
    }

    // An entry that hit a provider failure is skipped until skipUntil.
    private static final class Breaker {
        volatile long skipUntil;
    }
}
