package com.akto.dto.type;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import com.akto.dto.type.SingleTypeInfo.SuperType;
import com.akto.dto.type.URLMethods.Method;
import com.mongodb.BasicDBObject;

import org.junit.Test;

public class TestRequestTemplate {
    
    public RequestTemplate createRequestTemplate(boolean populateResponse) {

        Map<String, KeyTypes> parameters = new HashMap<>();
        Map<String, KeyTypes> headers = new HashMap<>();
        Map<Integer, RequestTemplate> responseTemplates = new HashMap<>();

        parameters.put("p1", new KeyTypes(new HashMap<>(), false));
        parameters.put("p2", new KeyTypes(new HashMap<>(), false));
        parameters.put("p3", new KeyTypes(new HashMap<>(), false));

        headers.put("h1", new KeyTypes(new HashMap<>(), false));
        headers.put("h2", new KeyTypes(new HashMap<>(), false));
        headers.put("h3", new KeyTypes(new HashMap<>(), false));

        if (populateResponse) {
            responseTemplates.put(200, createRequestTemplate(false));
        }

        return new RequestTemplate(parameters, responseTemplates, headers, new TrafficRecorder(new HashMap<>()));
    }

    @Test
    public void testCompareKeys() {
        URLTemplate urlTemplate = new URLTemplate(new String[]{""}, new SuperType[]{SuperType.STRING}, Method.POST);
        assertTrue(createRequestTemplate(true).compare(createRequestTemplate(true), urlTemplate));
        assertTrue(!createRequestTemplate(false).compare(createRequestTemplate(true), urlTemplate));
        assertTrue(!createRequestTemplate(false).compare(createRequestTemplate(false), urlTemplate));


        RequestTemplate a = createRequestTemplate(true);
        a.getHeaders().put("h4", new KeyTypes());
        assertTrue(a.compare(createRequestTemplate(true), urlTemplate));
        assertTrue(createRequestTemplate(true).compare(a, urlTemplate));

    }

    @Test
    public void testGetQueryJSONKeepsEqualsSignsInValues() {
        BasicDBObject query = RequestTemplate.getQueryJSON("/api/items?cursor=eyJpZCI6MX0=&filter=status=active&page=2");

        assertEquals("eyJpZCI6MX0=", query.get("cursor"));
        assertEquals("status=active", query.get("filter"));
        assertEquals("2", query.get("page"));
    }

    @Test
    public void testGetQueryJSONKeepsQuestionMarksInValues() {
        BasicDBObject query = RequestTemplate.getQueryJSON("/login?next=/cart?step=2&lang=en");

        assertEquals("/cart?step=2", query.get("next"));
        assertEquals("en", query.get("lang"));
    }

    @Test
    public void testGetQueryJSONSkipsParamsWithoutValue() {
        BasicDBObject query = RequestTemplate.getQueryJSON("/api/items?flag&empty=&page=2");

        assertEquals(1, query.size());
        assertEquals("2", query.get("page"));
    }
}
