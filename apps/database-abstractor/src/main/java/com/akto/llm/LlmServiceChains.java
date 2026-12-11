package com.akto.llm;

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
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;

/**
 * Per-service ordered model chain used when the caller has no account-level override: config from
 * llm_service_config (cached, refreshed off the call path) and a short skip window per entry after a
 * provider failure. The default is the caller's own env-based Azure tier: it is the whole chain when
 * nothing is configured, and the last entry (always tried) after a configured chain.
 */
public final class LlmServiceChains {

    public interface Call {
        String run(Model target) throws Exception;
    }

    static final long CONFIG_TTL_MS = 60_000;
    static final long SKIP_MS = 30_000;

    private static final LoggerMaker logger = new LoggerMaker(LlmServiceChains.class, LogDb.DB_ABS);

    static volatile Function<String, LlmServiceConfig> loader = LlmServiceConfigDao.instance::findByService;
    // An account's own model for a category (agent_models, saved from the dashboard's Agents page).
    static volatile Function<String, Model> accountModelLoader = AgentModelDao.instance::findByName;
    static volatile LongSupplier clock = System::currentTimeMillis;
    static volatile Executor refresher = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "llm-chain-refresh");
        t.setDaemon(true);
        return t;
    });

    // Service key -> agent_models category name (the reservedName the dashboard's Agents page saves the
    // account's model under). Same idea as the dashboard's LlmServiceChains.CATEGORY.
    static final Map<String, String> CATEGORY = new HashMap<>();
    static {
        for (String s : new String[] {"llm_response_v2", "agent-base-risk-score", "mini-testing-test-editor"}) {
            CATEGORY.put(s, "insights-analysis");
        }
        for (String s : new String[] {"endpoint-shield-settings-scan", "endpoint-shield-skill-validation",
                "ai-agent-shield-session-summary", "ai-agent-shield-schema-discovery",
                "endpoint-shield-mcp-metadata-validator"}) {
            CATEGORY.put(s, "guardrails");
        }
    }

    /** The agent_models category for a service key, or null when the service has none. */
    public static String categoryOf(String service) {
        return service == null ? null : CATEGORY.get(service);
    }

    private static final Map<String, Entry> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, AccountModel> ACCOUNT_MODELS = new ConcurrentHashMap<>();
    private static final Map<String, Breaker> BREAKERS = new ConcurrentHashMap<>();
    // The account model the current thread's call() put in its chain, so a Call can tell it apart.
    private static final ThreadLocal<Model> CURRENT_ACCOUNT_MODEL = new ThreadLocal<>();

    private LlmServiceChains() {
    }

    // Returns null when the last attempt got no usable answer; rethrows when it threw, so a chain
    // with nothing configured fails exactly like a plain Azure call.
    public static String call(String service, ModelTier handlerTier, Call call) throws Exception {
        logger.info("llm chain " + service + ": called");
        Integer accountId = Context.accountId.get();
        Model accountModel = accountModelFor(accountId, categoryOf(service));
        // 1. the account's own model for the service's category (agent_models), else 2. Akto's chain for
        // the service key (llm_service_config); either way 3. the handler's env Azure tier is the backup.
        List<Model> chain;
        if (accountModel != null) {
            chain = new ArrayList<>(defaults(handlerTier));
            chain.add(0, accountModel);
        } else {
            chain = chainFor(service, handlerTier);
        }
        CURRENT_ACCOUNT_MODEL.set(accountModel);
        try {
            return run(service, accountId, accountModel, chain, call);
        } finally {
            CURRENT_ACCOUNT_MODEL.remove();
        }
    }

    /** True when target is the account's own model in the chain the current thread is running. */
    public static boolean isAccountModel(Model target) {
        Model own = CURRENT_ACCOUNT_MODEL.get();
        return own != null && own == target;
    }

    private static String run(String service, Integer accountId, Model accountModel, List<Model> chain, Call call)
            throws Exception {
        int last = chain.size() - 1;
        Exception lastException = null;
        for (int i = 0; i <= last; i++) {
            Model target = chain.get(i);
            // an account's own model only affects that account's skip window
            String breakerKey = service + "|" + (target == accountModel ? accountId + ":" : "") + label(target);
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
                    logger.info("llm chain " + service + ": " + label(target) + " succeeded, response: " + result);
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

    /**
     * The account's own model for a category, cached per account and category for CONFIG_TTL_MS; null
     * when the account has none we can call (same usable rules as chain entries).
     */
    public static Model accountModelFor(Integer accountId, String category) {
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
                if (usable(service, model)) usable.add(model);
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

    /**
     * The model tried first for this service, as {@link #modelId}: the one that answers whenever
     * nothing is failing. Replies stored from any other model (an older config, a fallback) are stale.
     */
    public static String primaryModelId(String service, ModelTier handlerTier) {
        return modelId(chainFor(service, handlerTier).get(0));
    }

    /**
     * Which model an entry calls: provider and model (or Azure tier). Unlike {@link #label} it never
     * uses the display name, so renaming an entry does not make it a different model.
     */
    public static String modelId(Model model) {
        String modelName = model.getParams() != null ? model.getParams().get(Model.PARAM_MODEL) : null;
        if (notBlank(modelName)) return model.getType() + ":" + modelName.trim();
        ModelTier tier = tierOf(model);
        return model.getType() + ":" + (tier != null ? tier.name() : model.getName());
    }

    /**
     * Walks the whole configured chain the same way {@link #call} does (usable entries only; OPENAI
     * ahead of ANTHROPIC, then Azure) and returns the entry tried first, or null when no entry is usable.
     * Never the env default: that is not part of the stored config.
     */
    public static Model firstConfigured(String service, LlmServiceConfig config) {
        List<Model> chain = parse(service, config, Collections.<Model>emptyList());
        return chain.isEmpty() ? null : chain.get(0);
    }

    public static ModelTier tierOf(Model model) {
        try {
            return ModelTier.valueOf(model.getParams().get(Model.PARAM_TIER));
        } catch (Exception e) {
            return null;
        }
    }

    public static void reset() {
        CACHE.clear();
        ACCOUNT_MODELS.clear();
        BREAKERS.clear();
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
        if (model != null && model.getType() != null && model.getParams() != null) {
            if (model.getType() == ModelType.ANTHROPIC || model.getType() == ModelType.OPENAI) {
                ok = notBlank(model.getParams().get(Model.PARAM_MODEL)) && notBlank(model.getParams().get(Model.PARAM_API_KEY));
            } else if (model.getType() == ModelType.AZURE_OPENAI) {
                ok = tierOf(model) != null;
            }
        }
        if (!ok) logger.warn("llm chain " + service + ": ignoring unusable entry " + (model == null ? null : label(model)));
        return ok;
    }

    // The env-based default every caller already has: its own tier.
    private static List<Model> defaults(ModelTier handlerTier) {
        return Collections.singletonList(azure(handlerTier));
    }

    private static Model azure(ModelTier tier) {
        return new Model(tier.name(), ModelType.AZURE_OPENAI, Collections.singletonMap(Model.PARAM_TIER, tier.name()));
    }

    static String label(Model model) {
        if (notBlank(model.getName())) return model.getName();
        String modelName = model.getParams() != null ? model.getParams().get(Model.PARAM_MODEL) : null;
        return model.getType() + ":" + (notBlank(modelName) ? modelName : model.getParams());
    }

    private static boolean notBlank(String s) {
        return s != null && !s.trim().isEmpty();
    }

    private static final class AccountModel {
        final Model model;
        final long loadedAt;

        AccountModel(Model model, long loadedAt) {
            this.model = model;
            this.loadedAt = loadedAt;
        }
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

    // An entry that hit a provider failure is skipped until skipUntil.
    private static final class Breaker {
        volatile long skipUntil;
    }
}
