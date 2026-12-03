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
 * Endpoints whose requests (REQUEST_HEADER) or responses (RESPONSE_HEADER) carry a header with this name (exact,
 * case-insensitive), as recorded in single_type_info. The saved type picks the direction.
 */
public class HeaderTestingEndpoints extends TestingEndpoints {
    // beyond this many endpoints the filter (their urls) gets slow and nears mongo's 16MB query limit
    public static final int MAX_MATCHED_ENDPOINTS = 10_000;

    /** The header is on more endpoints than MAX_MATCHED_ENDPOINTS; the message is shown to the user as is. */
    public static class TooManyEndpointsException extends RuntimeException {
        public TooManyEndpointsException(String message) {
            super(message);
        }
    }

    private String headerName;

    // (apiCollectionId, method) -> urls of the endpoints with the header; looked up once per instance, since
    // returnFiltersMap() builds the filters for every collection type
    @BsonIgnore
    private Map<Integer, Map<String, List<String>>> matchedEndpoints;

    public HeaderTestingEndpoints(Type type, Operator operator, String headerName) {
        super(type == Type.RESPONSE_HEADER ? Type.RESPONSE_HEADER : Type.REQUEST_HEADER, operator);
        this.headerName = headerName;
    }

    // for the codec, which then sets the saved type and header name
    public HeaderTestingEndpoints() {
        super(Type.REQUEST_HEADER, Operator.OR);
    }

    @Override
    public void setType(Type type) {
        super.setType(type);
        this.matchedEndpoints = null;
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

        // request params are stored with responseCode -1, response params with their status code (200, 404, ...);
        // both forms use the {responseCode, isHeader, param, ...} index
        Bson direction = getType() == Type.RESPONSE_HEADER
            ? Filters.ne(SingleTypeInfo._RESPONSE_CODE, -1)
            : Filters.eq(SingleTypeInfo._RESPONSE_CODE, -1);
        Bson filter = Filters.and(
            direction,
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
                // the same endpoint can have the header under both spellings, or under several status codes
                if (!seen.add(apiCollectionId + " " + method + " " + url)) {
                    continue;
                }
                if (seen.size() > MAX_MATCHED_ENDPOINTS) {
                    throw new TooManyEndpointsException(String.format(
                        "%s header '%s' is on more than %,d endpoints. Use a more specific header.",
                        getType() == Type.RESPONSE_HEADER ? "Response" : "Request", headerName.trim(), MAX_MATCHED_ENDPOINTS));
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

    /** Looks up every header condition in the list, so one over the cap fails here (before anything is saved). */
    public static void checkWithinLimit(List<TestingEndpoints> conditions) {
        if (conditions == null) return;
        for (TestingEndpoints condition : conditions) {
            if (condition instanceof HeaderTestingEndpoints) {
                ((HeaderTestingEndpoints) condition).findMatchedEndpoints();
            }
        }
    }

    public String getHeaderName() {
        return headerName;
    }

    public void setHeaderName(String headerName) {
        this.headerName = headerName;
        this.matchedEndpoints = null;
    }
}
