package com.akto.utils.endpoint_vuln;

import com.akto.dao.monitoring.AppAiClassificationDao;
import com.akto.dto.monitoring.AppAiClassification;
import com.akto.util.AiAppCatalog;
import com.mongodb.client.model.Filters;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Decides which of a device's installed apps are AI-based: the default list in AiAppCatalog first, then the names listed as AI in the shared
 * app_ai_classifications collection. Nothing else is asked, so an app on neither list is not an AI app.
 */
public class AiAppFilter {

    private static final int LOOKUP_BATCH = 500;

    private AiAppFilter() {}

    /** The apps among {name, version, bundleId} that are AI-based. */
    static List<String[]> aiApps(Collection<String[]> apps) {
        List<String[]> ai = new ArrayList<>();
        Map<String, List<String[]>> notOnDefaultList = new LinkedHashMap<>();
        for (String[] app : apps) {
            if (AiAppCatalog.isKnownAiApp(app[0], app[2])) {
                ai.add(app);
            } else {
                notOnDefaultList.computeIfAbsent(AiAppCatalog.normalizeName(app[0]), key -> new ArrayList<>()).add(app);
            }
        }
        if (notOnDefaultList.isEmpty()) {
            return ai;
        }
        Set<String> listed = listedAsAi(notOnDefaultList.keySet());
        for (Map.Entry<String, List<String[]>> entry : notOnDefaultList.entrySet()) {
            if (listed.contains(entry.getKey())) {
                ai.addAll(entry.getValue());
            }
        }
        return ai;
    }

    private static Set<String> listedAsAi(Collection<String> keys) {
        Set<String> listed = new HashSet<>();
        List<String> all = new ArrayList<>(keys);
        for (int i = 0; i < all.size(); i += LOOKUP_BATCH) {
            List<String> chunk = all.subList(i, Math.min(i + LOOKUP_BATCH, all.size()));
            for (AppAiClassification doc : AppAiClassificationDao.instance.findAll(Filters.and(
                    Filters.in(AppAiClassificationDao.ID, chunk), Filters.eq(AppAiClassification.AI, true)))) {
                listed.add(doc.getId());
            }
        }
        return listed;
    }
}
