package com.akto.open_api.parser;

import static org.junit.Assert.*;

import java.util.ArrayList;

import org.junit.Test;

import com.akto.dao.context.Context;
import com.akto.dto.upload.SwaggerUploadLog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.swagger.parser.OpenAPIParser;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.parser.core.models.ParseOptions;

public class ParserRefParametersTest {

    // OpenAPI 3.1: a parameter $ref with fields beside it stays unresolved and has no `in`.
    private static final String SPEC = "{"
            + "\"openapi\":\"3.1.0\",\"info\":{\"title\":\"t\",\"version\":\"1\"},"
            + "\"servers\":[{\"url\":\"https://api.example.com/v2\"}],"
            + "\"components\":{\"parameters\":{"
            + "  \"Id\":{\"name\":\"id\",\"in\":\"path\",\"required\":true,\"schema\":{\"type\":\"string\"}},"
            + "  \"Version\":{\"name\":\"X-Version\",\"in\":\"header\",\"required\":true,\"schema\":{\"type\":\"string\"},\"example\":\"7\"}"
            + "}},"
            + "\"paths\":{\"/subscriptions/{id}/pause\":{\"post\":{"
            + "  \"parameters\":[{\"$ref\":\"#/components/parameters/Id\",\"description\":\"the subscription\"},"
            + "                  {\"$ref\":\"#/components/parameters/Version\",\"description\":\"api version\"}],"
            + "  \"requestBody\":{\"content\":{\"application/x-www-form-urlencoded\":{\"schema\":{"
            + "    \"type\":\"object\",\"required\":[\"pause_option\",\"meta\"],"
            + "    \"properties\":{"
            + "      \"pause_option\":{\"type\":\"string\",\"enum\":[\"immediately\",\"end_of_term\"],\"example\":null},"
            + "      \"meta\":{\"type\":\"object\",\"properties\":{\"note\":{\"type\":\"string\",\"example\":\"a b\"}}},"
            + "      \"tags\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"example\":[\"x\"]},"
            + "      \"optional_amount\":{\"type\":\"integer\"}"
            + "    }}}}},"
            + "  \"responses\":{\"200\":{\"description\":\"ok\"}}"
            + "}}}}";

    @Test
    public void refParametersWithSiblingsKeepServerHeadersAndFormBody() throws Exception {
        Context.accountId.set(1000000);
        ParseOptions options = new ParseOptions();
        options.setResolve(true);
        options.setResolveFully(false);
        OpenAPI openAPI = new OpenAPIParser().readContents(SPEC, null, options).getOpenAPI();

        ParserResult result = Parser.convertOpenApiToAkto(openAPI, "upload", true, new ArrayList<>(), true);

        assertEquals(1, result.getUploadLogs().size());
        SwaggerUploadLog log = result.getUploadLogs().get(0);
        JsonNode sample = new ObjectMapper().readTree(log.getAktoFormat());
        String path = sample.get("path").asText();
        assertTrue(path, path.startsWith("https://api.example.com/v2/subscriptions/"));
        assertTrue(path, path.endsWith("/pause"));
        assertFalse(path, path.contains("{id}"));

        JsonNode headers = new ObjectMapper().readTree(sample.get("requestHeaders").asText());
        assertEquals("7", headers.get("X-Version").asText());

        String body = sample.get("requestPayload").asText();
        assertTrue(body, body.contains("pause_option=immediately"));
        assertTrue(body, body.contains("meta[note]=a+b"));
        assertTrue(body, body.contains("tags[0]=x"));
        assertFalse(body, body.contains("optional_amount"));
        assertFalse(body, body.contains("typeName"));
    }
}
