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

import com.akto.dao.agents.LlmServiceConfigDao;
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
final class LlmServiceChains {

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

    private static final Map<String, Entry> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Breaker> BREAKERS = new ConcurrentHashMap<>();

    private LlmServiceChains() {}

    // Returns null when the last attempt got no usable answer; rethrows when it threw, so a chain
    // with nothing configured fails exactly like a plain Azure call.
    static String call(String service, ModelTier handlerTier, Call call) throws Exception {
        logger.info("llm chain " + service + ": called");
        List<Model> chain = chainFor(service, handlerTier);
        int last = chain.size() - 1;
        Exception lastException = null;
        for (int i = 0; i <= last; i++) {
            Model target = chain.get(i);
            Breaker breaker = BREAKERS.computeIfAbsent(service + "|" + label(target), k -> new Breaker());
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
                    logger.info("llm usage service=" + service + " provider=" + target.getType()
                            + " model=" + modelOf(target));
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

    // Akto's own OpenAI entries always use the client's default URL, never one from the config.
    private static Model withoutChatUrl(Model model) {
        if (model.getParams() == null || !model.getParams().containsKey(Model.PARAM_CHAT_COMPLETIONS_URL)) return model;
        Map<String, String> params = new HashMap<>(model.getParams());
        params.remove(Model.PARAM_CHAT_COMPLETIONS_URL);
        return new Model(model.getName(), model.getType(), params);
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
                ok = notBlank(model.getModelName()) && notBlank(model.getApiKey());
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

    // An entry that hit a provider failure is skipped until skipUntil.
    private static final class Breaker {
        volatile long skipUntil;
    }
}
