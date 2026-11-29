package com.akto.service.agentic;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;
import org.bson.conversions.Bson;

import com.akto.dao.SampleDataDao;
import com.akto.dto.traffic.SampleData;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;

/**
 * The captured content of one skill / plugin-bundled agent definition: its markdown and, for
 * skills, the evidence cyborg ingested with it. Replaces the browser walking every collection of
 * an asset (fetchApiInfosForCollection per collection, then fetchSampleData per candidate url) to
 * find the one sample that holds it — the asset's collections number in the hundreds, so one click
 * fired hundreds of requests. One indexed query (_id.apiCollectionId) narrowed by the url suffix
 * answers it, and the caller's hinted collection is tried alone first.
 */
public final class ComponentContentService {

    public enum Kind {
        SKILL("skills", "skill_name"),
        AGENT("agents", "agent_name");

        final String urlSegment;
        final String bodyNameField;

        Kind(String urlSegment, String bodyNameField) {
            this.urlSegment = urlSegment;
            this.bodyNameField = bodyNameField;
        }

        public static Kind fromString(String value) {
            for (Kind k : values()) {
                if (k.name().equalsIgnoreCase(value)) return k;
            }
            return null;
        }
    }

    public static final int MAX_COLLECTION_IDS = 5000;
    public static final int MAX_NAME_LENGTH = 200;
    // Same sample-bucket shape TrafficAction.fetchSampleData reads, which is what the browser used.
    private static final int MAX_SAMPLE_DOCS = 50;

    private ComponentContentService() {}

    /**
     * @return {markdown, evidence?, apiCollectionId} when found, or null when none of the collections
     *         holds a sample for this name. The caller distinguishes that from a failed lookup, which
     *         throws.
     */
    public static BasicDBObject find(Kind kind, String name, Integer hintCollectionId, Collection<Integer> collectionIds) {
        if (kind == null || StringUtils.isBlank(name) || collectionIds == null || collectionIds.isEmpty()) return null;

        Set<Integer> ids = new LinkedHashSet<>(collectionIds);
        if (hintCollectionId != null && ids.contains(hintCollectionId)) {
            BasicDBObject hit = findIn(kind, name, Collections.singletonList(hintCollectionId));
            if (hit != null) return hit;
            ids.remove(hintCollectionId);
        }
        if (ids.isEmpty()) return null;
        return findIn(kind, name, new ArrayList<>(ids));
    }

    private static BasicDBObject findIn(Kind kind, String name, List<Integer> ids) {
        // "/skills/<name>" at the end of the url — the stored url is either path-only or carries the
        // host, depending on the environment, so match the suffix rather than the whole string.
        Pattern urlSuffix = Pattern.compile("/" + kind.urlSegment + "/" + Pattern.quote(name) + "$", Pattern.CASE_INSENSITIVE);
        Bson filter = Filters.and(
                Filters.in("_id.apiCollectionId", ids),
                Filters.regex("_id.url", urlSuffix));
        List<SampleData> docs = SampleDataDao.instance.findAll(
                filter, 0, MAX_SAMPLE_DOCS, null, Projections.include("_id", SampleData.SAMPLES));

        // Hinted/earlier ids first, as the caller listed them.
        for (Integer id : ids) {
            for (SampleData doc : docs) {
                if (doc.getId() == null || doc.getId().getApiCollectionId() != id) continue;
                BasicDBObject parsed = parseLatest(kind, doc.getSamples(), name);
                if (parsed != null) {
                    parsed.put("apiCollectionId", id);
                    return parsed;
                }
            }
        }
        return null;
    }

    // The runtime appends samples, so the last is the latest (and the one carrying the newest evidence).
    private static BasicDBObject parseLatest(Kind kind, List<String> samples, String name) {
        if (samples == null) return null;
        for (int i = samples.size() - 1; i >= 0; i--) {
            BasicDBObject parsed = parseSample(kind, samples.get(i), name);
            if (parsed != null) return parsed;
        }
        return null;
    }

    /** Port of SkillComponentsView.jsx's parseSkillSample / PluginComponentsView.jsx's buildAgentMarkdown. */
    static BasicDBObject parseSample(Kind kind, String sample, String name) {
        try {
            BasicDBObject message = BasicDBObject.parse(sample);
            String bodyStr = null;
            Object request = message.get("request");
            if (request instanceof BasicDBObject) bodyStr = ((BasicDBObject) request).getString("body");
            if (StringUtils.isBlank(bodyStr)) bodyStr = message.getString("requestPayload");
            if (StringUtils.isBlank(bodyStr)) return null;
            BasicDBObject body = BasicDBObject.parse(bodyStr);

            String bodyName = body.getString(kind.bodyNameField);
            if (StringUtils.isBlank(bodyName) || !bodyName.toLowerCase(Locale.ROOT).equals(name.toLowerCase(Locale.ROOT))) {
                return null;
            }

            BasicDBObject out = new BasicDBObject();
            if (kind == Kind.AGENT) {
                String content = body.getString("agent_content");
                out.put("markdown", content == null ? "" : content);
                return out;
            }

            String description = body.getString("skill_description");
            String header = "# " + bodyName + "\n\n"
                    + (StringUtils.isNotBlank(description) ? "**" + description + "**\n\n" : "");
            String content = StringUtils.defaultString(body.getString("skill_content"));
            out.put("markdown", header + content);

            BasicDBObject evidence = new BasicDBObject();
            Object annotations = body.get("skill_annotations");
            evidence.put("annotations", annotations instanceof List ? annotations : new ArrayList<>());
            evidence.put("verdict", body.get("skill_verdict"));
            // Where skill_content starts in the markdown, so annotation offsets can be shifted onto it.
            evidence.put("contentOffset", header.length());
            out.put("evidence", evidence);
            return out;
        } catch (Exception e) {
            return null;
        }
    }
}
