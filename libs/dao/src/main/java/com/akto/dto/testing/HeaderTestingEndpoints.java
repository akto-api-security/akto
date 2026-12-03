package com.akto.dto.testing;

import com.akto.dao.MCollection;
import com.akto.dao.SingleTypeInfoDao;
import com.akto.dto.ApiCollectionUsers;
import com.akto.dto.ApiInfo;
import com.akto.dto.type.SingleTypeInfo;
import com.mongodb.BasicDBObject;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import org.apache.commons.lang3.NotImplementedException;
import org.bson.codecs.pojo.annotations.BsonIgnore;
import org.bson.conversions.Bson;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Endpoints whose requests carry a header with this name (exact, case-insensitive), as recorded in single_type_info.
 */
public class HeaderTestingEndpoints extends TestingEndpoints {
    private String headerName;

    // (apiCollectionId, method) -> urls of the endpoints with the header; looked up once per instance, since
    // returnFiltersMap() builds the filters for every collection type
    @BsonIgnore
    private Map<Integer, Map<String, List<String>>> matchedEndpoints;

    public HeaderTestingEndpoints(Operator operator, String headerName) {
        super(Type.HEADER, operator);
        this.headerName = headerName;
    }

    public HeaderTestingEndpoints() {
        super(Type.HEADER, Operator.OR);
    }

    @Override
    public List<ApiInfo.ApiInfoKey> returnApis() {
        throw new NotImplementedException();
    }

    @Override
    public boolean containsApi(ApiInfo.ApiInfoKey key) {
        return true;
    }

    private Map<Integer, Map<String, List<String>>> findMatchedEndpoints() {
        if (matchedEndpoints != null) {
            return matchedEndpoints;
        }
        Map<Integer, Map<String, List<String>>> matched = new HashMap<>();
        String name = headerName == null ? "" : headerName.trim();
        if (name.isEmpty()) {
            matchedEndpoints = matched;
            return matched;
        }

        // runtime stores header names lowercased; an $in on the exact names stays on the
        // {responseCode, isHeader, param, ...} index, unlike a case-insensitive regex
        Set<String> names = new LinkedHashSet<>();
        names.add(name);
        names.add(name.toLowerCase());

        Bson filter = Filters.and(
            Filters.eq(SingleTypeInfo._RESPONSE_CODE, -1),
            Filters.eq(SingleTypeInfo._IS_HEADER, true),
            Filters.in(SingleTypeInfo._PARAM, names)
        );
        Bson projection = Projections.include(SingleTypeInfo._API_COLLECTION_ID, SingleTypeInfo._URL, SingleTypeInfo._METHOD);

        Set<String> seen = new LinkedHashSet<>();
        try (MongoCursor<BasicDBObject> cursor = SingleTypeInfoDao.instance.getMCollection()
                .find(filter, BasicDBObject.class).projection(projection).cursor()) {
            while (cursor.hasNext()) {
                BasicDBObject sti = cursor.next();
                Object collectionId = sti.get(SingleTypeInfo._API_COLLECTION_ID);
                String url = sti.getString(SingleTypeInfo._URL);
                String method = sti.getString(SingleTypeInfo._METHOD);
                if (!(collectionId instanceof Number) || url == null || method == null) {
                    continue;
                }
                int apiCollectionId = ((Number) collectionId).intValue();
                // the same endpoint can have the header under both spellings
                if (!seen.add(apiCollectionId + " " + method + " " + url)) {
                    continue;
                }
                matched.computeIfAbsent(apiCollectionId, k -> new HashMap<>())
                    .computeIfAbsent(method, k -> new ArrayList<>())
                    .add(url);
            }
        }
        matchedEndpoints = matched;
        return matched;
    }

    @Override
    public Bson createFilters(ApiCollectionUsers.CollectionType type) {
        Map<Integer, Map<String, List<String>>> matched = findMatchedEndpoints();
        if (matched.isEmpty()) {
            return MCollection.noMatchFilter;
        }

        String prefix = getFilterPrefix(type);
        List<Bson> endpointFilters = new ArrayList<>();
        for (Map.Entry<Integer, Map<String, List<String>>> byCollection : matched.entrySet()) {
            for (Map.Entry<String, List<String>> byMethod : byCollection.getValue().entrySet()) {
                endpointFilters.add(Filters.and(
                    Filters.eq(prefix + SingleTypeInfo._API_COLLECTION_ID, byCollection.getKey()),
                    Filters.eq(prefix + SingleTypeInfo._METHOD, byMethod.getKey()),
                    Filters.in(prefix + SingleTypeInfo._URL, byMethod.getValue())
                ));
            }
        }
        return Filters.or(endpointFilters);
    }

    public String getHeaderName() {
        return headerName;
    }

    public void setHeaderName(String headerName) {
        this.headerName = headerName;
        this.matchedEndpoints = null;
    }
}
