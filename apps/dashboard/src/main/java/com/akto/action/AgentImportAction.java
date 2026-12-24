package com.akto.action;

import com.akto.dao.ApiCollectionsDao;
import com.akto.dao.ApiInfoDao;
import com.akto.dao.SampleDataDao;
import com.akto.dao.context.Context;
import com.akto.dao.upload.FileUploadsDao;
import com.akto.dto.ApiCollection;
import com.akto.dto.ApiInfo;
import com.akto.dto.HttpResponseParams;
import com.akto.dto.OriginalHttpRequest;
import com.akto.dto.OriginalHttpResponse;
import com.akto.dto.traffic.CollectionTags;
import com.akto.dto.traffic.SampleData;
import com.akto.dto.upload.FileUpload;
import com.akto.log.LoggerMaker;
import com.akto.mcp.JsonRpcSseResponse;
import com.akto.testing.ApiExecutor;
import com.akto.testing.HostValidator;
import com.akto.util.Constants;
import com.akto.util.HttpRequestResponseUtils;
import com.akto.utils.TestRoleAuthUtils;
import com.akto.utils.Utils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Updates;
import com.opensymphony.xwork2.Action;
import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.StringUtils;
import org.bson.types.ObjectId;

import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class AgentImportAction extends UserAction{

    private static final LoggerMaker loggerMaker = new LoggerMaker(AgentImportAction.class, LoggerMaker.LogDb.DASHBOARD);
    private static final ScheduledExecutorService executorService = Executors.newSingleThreadScheduledExecutor();

    @Getter @Setter
    private String url;

    @Getter @Setter
    private String testRoleId;

    @Getter @Setter
    private String requestBody;

    @Getter @Setter
    private Map<String, String> customHeaders;

    @Getter @Setter
    private String collectionName;

    @Getter @Setter
    private String customResponseBody;

    @Getter @Setter
    private Integer customResponseStatusCode;

    @Getter @Setter
    private Map<String, String> customResponseHeaders;

    @Getter @Setter
    private String miniTestingName;

    // GET or POST; when empty, POST if there is a request body, else GET
    @Getter @Setter
    private String method;

    @Getter @Setter
    private String uploadId;

    @Setter
    private boolean testOnly;

    @Getter
    private FileUpload.UploadStatus uploadStatus;

    @Getter
    private String errorMessage;

    @Getter
    private String sampleMessage;

    @Getter
    private String warning;

    @Getter
    private String previewMessage;

    private int apiCollectionId;

    // the agent's collection found by name when the import starts, or null to use the name's hash as its id
    private Integer agentCollectionId;

    // an event sent to the connection already imported under the agent name, rather than to a URL given with it
    private boolean urlFromAgentName;

    // request headers of the agent's WebSocket connection, reused for an event sent to it by agent name
    private Map<String, List<String>> connectionHeaders = new HashMap<>();

    private void updateUpload(ObjectId id, FileUpload.UploadStatus status, String error) {
        try {
            FileUploadsDao.instance.updateOne(
                Filters.eq(Constants.ID, id),
                Updates.combine(Updates.set("uploadStatus", status.name()), Updates.set("fatalError", error),
                        Updates.set("sampleMessage", sampleMessage), Updates.set("warning", warning))
            );
        } catch (Exception e) {
            loggerMaker.error("Error updating agent import upload " + id + ": " + e.getMessage(), LoggerMaker.LogDb.DASHBOARD);
        }
    }

    public String fetchAgentImportStatus() {
        try {
            FileUpload upload = FileUploadsDao.instance.findOne(Filters.eq(Constants.ID, new ObjectId(uploadId)));
            if (upload == null) {
                addActionError("Invalid upload id");
                return Action.ERROR.toUpperCase();
            }
            uploadStatus = upload.getUploadStatus();
            errorMessage = upload.getFatalError();
            sampleMessage = upload.getSampleMessage();
            warning = upload.getWarning();
            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            addActionError("Invalid upload id");
            return Action.ERROR.toUpperCase();
        }
    }

    public String previewAgentImport() {
        try {
            if (StringUtils.isEmpty(url) || isWebSocketUrl(url)) {
                return Action.SUCCESS.toUpperCase();
            }
            OriginalHttpRequest request = buildRequest();
            Set<String> sentHeaders = new HashSet<>(request.getHeaders().keySet());
            if (!StringUtils.isEmpty(testRoleId)) {
                TestRoleAuthUtils.addTestRoleHeaderNames(request, testRoleId);
            }
            for (Map.Entry<String, List<String>> header : request.getHeaders().entrySet()) {
                if (!sentHeaders.contains(header.getKey())) {
                    header.setValue(Collections.singletonList(TEST_ROLE_HEADER_PLACEHOLDER));
                }
            }
            request.getHeaders().remove(Constants.AKTO_IGNORE_FLAG);

            previewMessage = convertToMessage(request.getUrl(), request.getHeaders(), request.getMethod(),
                    request.getBody(), new OriginalHttpResponse("", new HashMap<>(), 0), "HTTP/1.1", null);
            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.error("Error previewing agent import: " + e.getMessage(), LoggerMaker.LogDb.DASHBOARD);
            return Action.SUCCESS.toUpperCase();
        }
    }

    public String importTestedAgent() {
        try {
            FileUpload upload = FileUploadsDao.instance.findOne(Filters.eq(Constants.ID, new ObjectId(uploadId)));
            if (upload == null || upload.getUploadType() != FileUpload.UploadType.AGENT_URL_TEST
                    || upload.getUploadStatus() != FileUpload.UploadStatus.SUCCEEDED || StringUtils.isEmpty(upload.getSampleMessage())) {
                addActionError("Preview the response first, then import the agent");
                return Action.ERROR.toUpperCase();
            }
            if (!StringUtils.isEmpty(upload.getWarning())) {
                addActionError(upload.getWarning());
                return Action.ERROR.toUpperCase();
            }
            sampleMessage = upload.getSampleMessage();
            url = BasicDBObject.parse(sampleMessage).getString("path");
            agentCollectionId = findAgentCollectionId(importCollectionName());
            createApiCollectionFromUrl();
            saveToDatabase(Collections.singletonList(sampleMessage));
            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.error("Error importing tested agent " + uploadId + ": " + e.getMessage(), LoggerMaker.LogDb.DASHBOARD);
            addActionError("Error importing the agent: " + e.getMessage());
            return Action.ERROR.toUpperCase();
        }
    }

    public String importFromUrl() {
        try {
            // no URL with an event: send it to the WebSocket connection imported earlier under this agent name
            if (StringUtils.isEmpty(url) && !StringUtils.isEmpty(collectionName) && !StringUtils.isEmpty(requestBody)) {
                agentCollectionId = findAgentCollectionId(collectionName.trim());
                url = loadConnectionUrl(agentCollectionId != null ? agentCollectionId : collectionName.trim().hashCode());
                if (url == null) {
                    addActionError("No WebSocket connection for this agent, import its WebSocket URL first");
                    return Action.ERROR.toUpperCase();
                }
                urlFromAgentName = true;
            }

            if (StringUtils.isEmpty(url)) {
                addActionError("URL is required");
                return Action.ERROR.toUpperCase();
            }

            // looked up here, where the request's dashboard and user scope the search as creating a collection does
            if (agentCollectionId == null) {
                agentCollectionId = findAgentCollectionId(importCollectionName());
            }

            if (isWebSocketUrl(url) && StringUtils.isEmpty(miniTestingName) && StringUtils.isEmpty(customResponseBody)) {
                addActionError("WebSocket agents are reached via a mini-testing module, select one");
                return Action.ERROR.toUpperCase();
            }

            loggerMaker.info("Starting URL import for: " + url, LoggerMaker.LogDb.DASHBOARD);

            // a WebSocket URL without an event imports only the agent's connection
            boolean connectionOnly = isWebSocketUrl(url) && StringUtils.isEmpty(requestBody);
            testOnly = testOnly && !isWebSocketUrl(url) && StringUtils.isEmpty(customResponseBody);

            FileUpload upload = new FileUpload(testOnly ? FileUpload.UploadType.AGENT_URL_TEST : FileUpload.UploadType.AGENT_URL,
                    FileUpload.UploadStatus.IN_PROGRESS);
            ObjectId id = FileUploadsDao.instance.insertOne(upload).getInsertedId().asObjectId().getValue();
            uploadId = id.toString();

            // Execute API call in separate thread; the UI polls fetchAgentImportStatus, which reports a failure
            int accountId = Context.accountId.get();
            executorService.schedule(new Runnable() {
                public void run() {
                    Context.accountId.set(accountId);
                    try {
                        if (connectionOnly) {
                            importWebSocketConnection();
                        } else {
                            executeApiCall();
                        }
                        updateUpload(id, FileUpload.UploadStatus.SUCCEEDED, null);
                    } catch (Exception e) {
                        updateUpload(id, FileUpload.UploadStatus.FAILED, e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                    }
                }
            }, 0, TimeUnit.SECONDS);

            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.error("Error during URL import: " + e.getMessage(), LoggerMaker.LogDb.DASHBOARD);
            e.printStackTrace();
            addActionError("Error importing from URL: " + e.getMessage());
            return Action.ERROR.toUpperCase();
        }
    }

    // the agent name, else the target's host
    private String importCollectionName() throws Exception {
        return !StringUtils.isEmpty(collectionName)
                ? collectionName.trim()
                : HttpRequestResponseUtils.extractHostFromUrl(httpScheme(url));
    }


    Integer findAgentCollectionId(String name) {
        try {
            ApiCollection collection = ApiCollectionsDao.instance.findByName(name);
            if (collection == null || collection.getTagsList() == null) {
                return null;
            }
            boolean agentCollection = collection.getTagsList().stream()
                    .anyMatch(tag -> Constants.AKTO_GEN_AI_TAG.equals(tag.getKeyName()));
            return agentCollection ? collection.getId() : null;
        } catch (Exception e) {
            loggerMaker.error("Error finding agent collection " + name + ": " + e.getMessage(), LoggerMaker.LogDb.DASHBOARD);
            return null;
        }
    }

    private void createApiCollectionFromUrl() {
        try {
            String name = importCollectionName();

            // an AI agent collection of this name, else one at the name's hash (also a host's traffic collection)
            int id = agentCollectionId != null ? agentCollectionId : name.hashCode();

            // Check if collection already exists for this host
            ApiCollection existingCollection = ApiCollectionsDao.instance.findOne(Filters.eq(Constants.ID, id));
            if (existingCollection != null) {
                apiCollectionId = existingCollection.getId();
                loggerMaker.info("Found existing API collection with ID: " + apiCollectionId + " for name: " + name, LoggerMaker.LogDb.DASHBOARD);
                // Add Gen AI tag if not already present
                addGenAiTagIfNeeded(existingCollection);
                return;
            }

            // Create new collection using DAO
            ApiCollection newCollection = ApiCollection.createManualCollection(id, name);

            // Insert the new collection
            ApiCollectionsDao.instance.insertOne(newCollection);
            apiCollectionId = newCollection.getId();

            // Add Gen AI tag to the new collection
            addGenAiTagToCollection(apiCollectionId);
            loggerMaker.info("Created new API collection with ID: " + apiCollectionId + " for name: " + name, LoggerMaker.LogDb.DASHBOARD);

        } catch (Exception e) {
            loggerMaker.error("Error creating API collection from URL: " + e.getMessage(), LoggerMaker.LogDb.DASHBOARD);
            throw new RuntimeException("Failed to create API collection", e);
        }
    }

    private void addGenAiTagIfNeeded(ApiCollection collection) {
        try {
            // Check if Gen AI tag already exists
            List<CollectionTags> existingTags = collection.getTagsList();
            boolean hasGenAiTag = existingTags != null && existingTags.stream()
                .anyMatch(tag -> Constants.AKTO_GEN_AI_TAG.equals(tag.getKeyName()));

            if (!hasGenAiTag) {
                addGenAiTagToCollection(collection.getId());
            }
        } catch (Exception e) {
            loggerMaker.error("Error checking/adding Gen AI tag: " + e.getMessage(), LoggerMaker.LogDb.DASHBOARD);
        }
    }

    private void addGenAiTagToCollection(int collectionId) {
        try {
            List<CollectionTags> tagsList = Collections.singletonList(
                new CollectionTags(Context.now(), Constants.AKTO_GEN_AI_TAG, "Gen AI Import", CollectionTags.TagSource.USER)
            );

            FindOneAndUpdateOptions updateOptions = new FindOneAndUpdateOptions();
            updateOptions.returnDocument(ReturnDocument.AFTER);

            ApiCollectionsDao.instance.getMCollection()
                .findOneAndUpdate(
                    Filters.eq(ApiCollection.ID, collectionId),
                    Updates.addToSet(ApiCollection.TAGS_STRING, tagsList.get(0)),
                    updateOptions
                );

            loggerMaker.info("Added Gen AI tag to collection ID: " + collectionId, LoggerMaker.LogDb.DASHBOARD);
        } catch (Exception e) {
            loggerMaker.error("Error adding Gen AI tag to collection: " + e.getMessage(), LoggerMaker.LogDb.DASHBOARD);
        }
    }

    private OriginalHttpRequest buildRequest() {
        boolean webSocket = isWebSocketUrl(url);
        Map<String, List<String>> headers = new HashMap<>(connectionHeaders);
        headers.put("Content-Type", Arrays.asList("application/json"));

        String method = !StringUtils.isEmpty(this.method) ? this.method.toUpperCase()
                : !StringUtils.isEmpty(requestBody) ? "POST" : "GET";
        String body = "GET".equals(method) && !webSocket ? null : requestBody;
        // a WebSocket event is sent by mini-testing over the agent's connection
        OriginalHttpRequest request = webSocket ? webSocketRequest(url, requestBody, headers)
                : new OriginalHttpRequest(url, "", method, body, headers, "HTTP/1.1");

        addCustomHeaders(headers);
        if (!webSocket && "POST".equals(method) && JsonRpcSseResponse.requestId(body) != null
                && HttpRequestResponseUtils.getHeaderValue(headers, HttpRequestResponseUtils.HEADER_ACCEPT) == null) {
            headers.put(HttpRequestResponseUtils.HEADER_ACCEPT, Collections.singletonList(JsonRpcSseResponse.DEFAULT_ACCEPT));
        }
        return request;
    }

    private void executeApiCall() throws Exception {
        boolean webSocket = isWebSocketUrl(url);
        OriginalHttpRequest request = buildRequest();
        Map<String, List<String>> headers = request.getHeaders();
        String method = request.getMethod();
        String body = request.getBody();

        OriginalHttpResponse response;
        if (!StringUtils.isEmpty(customResponseBody)) {
            // User supplied the expected response directly (e.g. the target is unreachable from
            // the dashboard's network) — skip the live call and save that response as-is.
            loggerMaker.info("Using user-provided custom response for URL: " + url, LoggerMaker.LogDb.DASHBOARD);
            Map<String, List<String>> customRespHeaders = new HashMap<>();
            if (customResponseHeaders != null) {
                for (Map.Entry<String, String> entry : customResponseHeaders.entrySet()) {
                    if (!StringUtils.isEmpty(entry.getKey())) {
                        customRespHeaders.put(entry.getKey(), Arrays.asList(entry.getValue()));
                    }
                }
            }
            int statusCode = customResponseStatusCode != null ? customResponseStatusCode : 200;
            response = new OriginalHttpResponse(customResponseBody, customRespHeaders, statusCode);
        } else {
            response = sendRequest(request, 5 * 60);
            // mini-testing answers an event with its reply frames (200) or why it got none (a refused or closed
            // connection, a timeout): that is a failed import, not the agent's reply
            if (webSocket && response.getStatusCode() != 200) {
                throw new Exception(webSocketFailure("WebSocket event", response));
            }
        }

        // an event's frames have no headers: the ones mini-testing sends back with them are the handshake's, so they
        // go on the connection string
        Map<String, List<String>> handshakeHeaders = new HashMap<>();
        if (webSocket) {
            if (response.getHeaders() != null) {
                handshakeHeaders.putAll(response.getHeaders());
            }
            response = new OriginalHttpResponse(response.getBody(), new HashMap<>(), response.getStatusCode());
        } else {
            response = resolveStreamedResponse(body, response);
        }

        try {
            // Remove x-akto-ignore header before converting to message
            headers.remove(Constants.AKTO_IGNORE_FLAG);

            // a WebSocket event and the agent's reply are saved as request/response of "WS /<event type>",
            // with the frames as events, as WebSocket discovery and HAR imports save them
            String message = webSocket
                    ? convertToMessage("/" + messageType(requestBody), headers, "WS", requestBody, response, WEBSOCKET_TYPE,
                            webSocketEvents(requestBody, response))
                    : convertToMessage(url, headers, method, body, response, "HTTP/1.1", null);
            sampleMessage = message;
            if (!webSocket && !HttpResponseParams.validHttpResponseCode(response.getStatusCode())) {
                warning = "The agent replied with HTTP " + response.getStatusCode()
                        + (testOnly ? ", so it can't be imported. Only 2xx replies are saved: check the URL, method, request body, headers and test role, then preview the response again."
                                : ", so no endpoint was added. Only 2xx replies are saved: check the URL, method, request body, headers and test role.");
            }
            if (testOnly) {
                return;
            }
            createApiCollectionFromUrl();

            List<String> messages = new ArrayList<>();
            // an event sent to a URL given with it: the agent's connection string is saved too, if it has none yet,
            // so its tests and later events (by agent name) find the connection
            if (webSocket && !urlFromAgentName && !hasConnectionString(apiCollectionId)) {
                messages.add(connectionMessage(headers, new OriginalHttpResponse("", handshakeHeaders, 101)));
            }
            messages.add(message);
            saveToDatabase(messages);
        } catch (Exception e) {
            loggerMaker.error("Error during async API execution: " + e.getMessage(), LoggerMaker.LogDb.DASHBOARD);
            e.printStackTrace();
            throw e;
        }
    }

    private static OriginalHttpResponse resolveStreamedResponse(String requestBody, OriginalHttpResponse response) {
        if (!HttpResponseParams.validHttpResponseCode(response.getStatusCode())
                || !StringUtils.containsIgnoreCase(HttpRequestResponseUtils.getHeaderValue(response.getHeaders(),
                        HttpRequestResponseUtils.CONTENT_TYPE), HttpRequestResponseUtils.TEXT_EVENT_STREAM_CONTENT_TYPE)) {
            return response;
        }

        JsonNode requestId = JsonRpcSseResponse.requestId(requestBody);
        if (requestId == null) {
            return response;
        }
        JsonNode result = JsonRpcSseResponse.findBufferedReply(requestId, response.getBody());
        if (result == null) {
            throw new IllegalStateException("The event stream ended without a matching JSON-RPC response");
        }
        if (result.hasNonNull("error") || !result.hasNonNull("result")
                || result.path("result").path("isError").booleanValue()) {
            throw new IllegalStateException("The endpoint returned a JSON-RPC error or a failed tool result");
        }

        Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        headers.putAll(response.getHeaders());
        headers.remove(HttpRequestResponseUtils.CONTENT_TYPE);
        headers.remove("Content-Length");
        headers.remove("Content-Encoding");
        headers.remove("Transfer-Encoding");
        headers.put("content-type", Collections.singletonList(HttpRequestResponseUtils.APPLICATION_JSON));
        return new OriginalHttpResponse(result.toString(), headers, response.getStatusCode());
    }

    // throws when the request got no response: its test role failed, mini-testing said why, or nothing answered
    private OriginalHttpResponse sendRequest(OriginalHttpRequest request, int hybridTimeoutSeconds) throws Exception {
        try {
            OriginalHttpResponse response;
            if (!StringUtils.isEmpty(miniTestingName)) {
                // Target is internal to the customer's network — have their mini-testing send it. The role is
                // applied there too, as in tests, so its login reaches the customer's login servers: the dashboard
                // only adds the role's auth header names, and mini-testing sends back the values it put in them, so
                // the saved sample has the auth headers a test with the role replaces
                if (!StringUtils.isEmpty(testRoleId)) {
                    TestRoleAuthUtils.addTestRoleHeaderNames(request, testRoleId);
                    request.getHeaders().put(Constants.AKTO_TEST_ROLE_ID_HEADER, new ArrayList<>(Arrays.asList(testRoleId)));
                }
                loggerMaker.info("Sending request via mini-testing " + miniTestingName + " for URL: " + url, LoggerMaker.LogDb.DASHBOARD);
                try {
                    if (!isWebSocketUrl(url) && JsonRpcSseResponse.forPost(request.getMethod(), request.getBody()) != null) {
                        request.getHeaders().put(JsonRpcSseResponse.MINI_TESTING_HEADER, Collections.singletonList("true"));
                    }
                    response = com.akto.testing.Utils.runRequestOnHybridTesting(request, miniTestingName, hybridTimeoutSeconds);
                } finally {
                    // These headers are for mini-testing only.
                    request.getHeaders().remove(Constants.AKTO_TEST_ROLE_ID_HEADER);
                    request.getHeaders().remove(JsonRpcSseResponse.MINI_TESTING_HEADER);
                }
                takeAppliedAuth(response, request.getHeaders());
            } else {
                if (!StringUtils.isEmpty(testRoleId)) {
                    // Auth goes on the request's own headers, so it's also in the saved sample: a test with the role
                    // replaces auth headers that are present in the sample
                    TestRoleAuthUtils.applyTestRoleAuth(request, testRoleId);
                }
                response = ApiExecutor.sendAgentImportRequest(request, HostValidator.SKIP_SSRF_CHECK);
            }
            if (response == null || response.getStatusCode() <= 0) {
                throw new Exception(noResponseReason(response));
            }
            loggerMaker.info("Successfully received response from URL", LoggerMaker.LogDb.DASHBOARD);
            return response;
        } catch (Exception e) {
            loggerMaker.error("Error calling URL: " + url + " - " + e.getMessage(), LoggerMaker.LogDb.DASHBOARD);
            throw e;
        }
    }

    // a request that got no response: mini-testing said why (status 0 with an error, e.g. the role's login
    // failed), mini-testing never answered, or the target didn't
    private String noResponseReason(OriginalHttpResponse response) {
        String error = errorOf(response);
        if (StringUtils.isEmpty(miniTestingName)) {
            return "No response received from URL: " + url;
        }
        return error != null ? "Mini-testing " + miniTestingName + ": " + error : "No response from mini-testing " + miniTestingName;
    }

    // a WebSocket handshake or event that mini-testing answered with an error status, with its reason if it gave one
    private static String webSocketFailure(String what, OriginalHttpResponse response) {
        String failure = what + " failed with HTTP " + response.getStatusCode();
        String error = errorOf(response);
        return error != null ? failure + ": " + error : failure;
    }

    // the "error" mini-testing puts in the body of a response it could not get, if any
    private static String errorOf(OriginalHttpResponse response) {
        if (response == null || StringUtils.isEmpty(response.getBody())) {
            return null;
        }
        try {
            String error = BasicDBObject.parse(response.getBody()).getString("error");
            return StringUtils.isEmpty(error) ? null : error;
        } catch (Exception e) {
            return null;
        }
    }

    // the auth headers mini-testing applied for the test role come back on the response as an internal header: they
    // go on the request, so into the saved sample, and the internal header is dropped from the response
    static void takeAppliedAuth(OriginalHttpResponse response, Map<String, List<String>> requestHeaders) {
        if (response == null || response.getHeaders() == null || !response.getHeaders().containsKey(Constants.AKTO_APPLIED_AUTH_HEADER)) {
            return;
        }
        Map<String, List<String>> responseHeaders = new HashMap<>(response.getHeaders());
        List<String> applied = responseHeaders.remove(Constants.AKTO_APPLIED_AUTH_HEADER);
        response.setHeaders(responseHeaders);
        if (applied == null || applied.isEmpty() || StringUtils.isEmpty(applied.get(0))) {
            return;
        }
        try {
            BasicDBObject auth = BasicDBObject.parse(applied.get(0));
            for (String name : auth.keySet()) {
                requestHeaders.put(name, new ArrayList<>(Arrays.asList(auth.getString(name))));
            }
        } catch (Exception e) {
            loggerMaker.error("Could not read the auth mini-testing applied: " + e.getMessage(), LoggerMaker.LogDb.DASHBOARD);
        }
    }

    private void addCustomHeaders(Map<String, List<String>> headers) {
        if (customHeaders != null) {
            for (Map.Entry<String, String> entry : customHeaders.entrySet()) {
                if (!StringUtils.isEmpty(entry.getKey())) {
                    headers.put(entry.getKey(), Arrays.asList(entry.getValue()));
                }
            }
        }
    }

    private static final String WEBSOCKET_TYPE = "WEBSOCKET";
    private static final String TEST_ROLE_HEADER_PLACEHOLDER = "<set from test role when sent>";
    // how long a connection import waits for mini-testing to check the connection (in the background, the UI polls
    // fetchAgentImportStatus), as long as an event import waits, since mini-testing may first run the role's login
    private static final int CONNECTION_CHECK_TIMEOUT_SECONDS = 5 * 60;

    /*
     * A WebSocket URL without an event is the agent's connection string, which its events and WebSocket tests
     * connect to. Mini-testing does the handshake first and it is saved only if accepted (101), so a wrong URL
     * or an expired session fails the import.
     */
    private void importWebSocketConnection() throws Exception {
        Map<String, List<String>> headers = new HashMap<>();
        addCustomHeaders(headers);
        // with a custom response there's no live call, so an accepted handshake without headers is saved
        OriginalHttpResponse handshake = new OriginalHttpResponse("", new HashMap<>(), 101);
        if (StringUtils.isEmpty(customResponseBody)) {
            // saved as mini-testing returned it: 101 with the server's headers and no body, as a connection string's must be
            handshake = sendRequest(webSocketRequest(url, "", headers), CONNECTION_CHECK_TIMEOUT_SECONDS);
            if (handshake.getStatusCode() != 101) {
                throw new Exception(webSocketFailure("WebSocket handshake", handshake));
            }
        }

        sampleMessage = connectionMessage(headers, handshake);
        createApiCollectionFromUrl();
        saveToDatabase(Arrays.asList(sampleMessage));
    }

    // the agent's connection string: its handshake with the headers it was sent with, and mini-testing's 101 with the
    // server's response headers
    private String connectionMessage(Map<String, List<String>> requestHeaders, OriginalHttpResponse handshake) throws Exception {
        Map<String, List<String>> headers = new HashMap<>(requestHeaders);
        // an event's, not the handshake's
        headers.keySet().removeIf(name -> name.equalsIgnoreCase("content-type"));
        // a handshake's own headers, as a captured one has them: the inventory lists an endpoint by its params
        headers.put("host", Arrays.asList(new java.net.URI(httpScheme(url)).getRawAuthority()));
        headers.put("upgrade", Arrays.asList("websocket"));
        headers.put("connection", Arrays.asList("Upgrade"));
        return convertToMessage(httpScheme(url), headers, "GET", "", handshake, WEBSOCKET_TYPE, null);
    }

    private static boolean hasConnectionString(int collectionId) {
        return ApiInfoDao.instance.findOne(Filters.and(
                Filters.eq(ApiInfo.ID_API_COLLECTION_ID, collectionId), Filters.eq(ApiInfo.IS_CONNECTION_STRING, true))) != null;
    }

    // sent to mini-testing as the http(s) handshake URL marked WEBSOCKET; an empty body means only the handshake
    private static OriginalHttpRequest webSocketRequest(String url, String body, Map<String, List<String>> headers) {
        return new OriginalHttpRequest(httpScheme(url), "", "GET", body, headers, WEBSOCKET_TYPE);
    }

    // the agent's connection string as a ws(s) URL, keeping its request headers for the event; null if none
    String loadConnectionUrl(int collectionId) throws Exception {
        ApiInfo connection = ApiInfoDao.instance.findOne(Filters.and(
                Filters.eq(ApiInfo.ID_API_COLLECTION_ID, collectionId), Filters.eq(ApiInfo.IS_CONNECTION_STRING, true)));
        if (connection == null) {
            return null;
        }
        SampleData sampleData = SampleDataDao.instance.fetchSampleDataForApi(collectionId, connection.getId().getUrl(), connection.getId().getMethod());
        if (sampleData != null && sampleData.getSamples() != null && !sampleData.getSamples().isEmpty()) {
            String sampleHeaders = BasicDBObject.parse(sampleData.getSamples().get(0)).getString("requestHeaders");
            if (sampleHeaders != null) {
                Map<String, Object> headerMap = mapper.readValue(sampleHeaders, Map.class);
                for (Map.Entry<String, Object> header : headerMap.entrySet()) {
                    connectionHeaders.put(header.getKey(), new ArrayList<>(Arrays.asList(String.valueOf(header.getValue()))));
                }
            }
        }
        return connection.getId().getUrl().replaceFirst("(?i)^http(s?)://", "ws$1://");
    }

    private static boolean isWebSocketUrl(String url) {
        return url != null && url.trim().toLowerCase().matches("^wss?://.*");
    }

    // ws(s) isn't a java.net.URL protocol, so the handshake URL is stored as http(s)
    private static String httpScheme(String url) {
        return url.trim().replaceFirst("(?i)^ws(s?)://", "http$1://");
    }

    // a WebSocket event's endpoint is named after its type, as WebSocket discovery does
    static String messageType(String event) {
        try {
            // a ["name",data] event is named by its first element, with or without a packet code before it
            JsonNode node = mapper.readTree(event.replaceFirst("^\\s*\\d+(?=\\[)", ""));
            if (node != null && node.isArray() && node.size() > 1 && node.get(1).isObject()
                    && node.get(0).asText().matches("[\\w.:-]{1,64}")) {
                return node.get(0).asText();
            }
            for (String key : Arrays.asList("type", "messageType", "event")) {
                if (node != null && node.hasNonNull(key)) {
                    return node.get(key).asText();
                }
            }
        } catch (Exception e) {
            // not JSON
        }
        return "data_frame";
    }

    // the event sent (incoming, as the server sees it) and each frame of the agent's reply (outgoing); mini-testing
    // returns several reply frames as a JSON array
    private static String webSocketEvents(String event, OriginalHttpResponse response) throws Exception {
        List<Map<String, Object>> events = new ArrayList<>();
        events.add(webSocketEvent("incoming", event));
        String reply = response.getBody();
        // any other status is mini-testing's error, not a frame
        if (response.getStatusCode() == 200 && !StringUtils.isEmpty(reply)) {
            JsonNode frames = null;
            try {
                frames = mapper.readTree(reply);
            } catch (Exception e) {
                // a single frame that isn't JSON
            }
            if (frames != null && frames.isArray()) {
                for (JsonNode frame : frames) {
                    events.add(webSocketEvent("outgoing", frame.isTextual() ? frame.asText() : frame.toString()));
                }
            } else {
                events.add(webSocketEvent("outgoing", reply));
            }
        }
        return mapper.writeValueAsString(events);
    }

    private static Map<String, Object> webSocketEvent(String direction, String payload) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("direction", direction);
        event.put("opcode", 1);
        event.put("payload", payload);
        event.put("fin", true);
        event.put("timestamp", Context.now());
        return event;
    }

    private final static ObjectMapper mapper = new ObjectMapper();

    private String convertToMessage(String url, Map<String, List<String>> requestHeaders, String method, String requestBody, OriginalHttpResponse response, String type, String events) throws Exception {
        Map<String, String> result = new HashMap<>();

        Map<String, String> requestHeadersFlat = flattenHeaders(requestHeaders);
        Map<String, String> responseHeadersFlat = flattenHeaders(response.getHeaders());

        result.put("akto_account_id", Context.accountId.get() + "");
        result.put("path", url);
        result.put("requestHeaders", mapper.writeValueAsString(requestHeadersFlat));
        result.put("method", method);
        result.put("requestPayload", requestBody != null ? requestBody : "");
        result.put("responsePayload", response.getBody() != null ? response.getBody() : "");
        result.put("ip", "null");
        result.put("time", Context.now() + "");
        result.put("statusCode", response.getStatusCode() + "");
        result.put("type", type);
        if (events != null) {
            result.put("events", events);
        }

        // statusCode <= 0 means the call never got a real response (SSRF block, DNS/connection
        // failure, etc). The runtime pipeline's filterHttpResponseParams() drops any non-2xx/302
        // status code unless source == POSTMAN, which is the existing carve-out for "no response"
        // imports (e.g. Postman collections without live responses) — reuse it here so the
        // attempted call still shows up instead of being silently discarded downstream.
        boolean isNoResponse = response.getStatusCode() <= 0;
        result.put("status", isNoResponse ? "ERROR" : "OK");
        result.put("contentType", getContentTypeFromHeaders(response.getHeaders()));
        result.put("source", (isNoResponse ? HttpResponseParams.Source.POSTMAN : HttpResponseParams.Source.HAR).name());

        result.put("responseHeaders", mapper.writeValueAsString(responseHeadersFlat));

        return mapper.writeValueAsString(result);
    }

    private Map<String, String> flattenHeaders(Map<String, List<String>> headers) {
        Map<String, String> flattened = new HashMap<>();
        if (headers != null) {
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                if (entry.getValue() != null && !entry.getValue().isEmpty()) {
                    flattened.put(entry.getKey(), entry.getValue().get(0));
                }
            }
        }
        return flattened;
    }

    private String getContentTypeFromHeaders(Map<String, List<String>> headers) {
        if (headers != null) {
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                if ("Content-Type".equalsIgnoreCase(entry.getKey()) && !entry.getValue().isEmpty()) {
                    return entry.getValue().get(0);
                }
            }
        }
        return "application/json";
    }

    private void saveToDatabase(List<String> messages) throws Exception {
        String topic = System.getenv("AKTO_KAFKA_TOPIC_NAME");
        if (topic == null) topic = "akto.api.logs";

        loggerMaker.info("Saving imported data to database for collection: " + apiCollectionId, LoggerMaker.LogDb.DASHBOARD);

        List<String> errors = new ArrayList<>();
        Utils.pushDataToKafka(apiCollectionId, topic, messages, errors, true, true, true);
        if (warning == null && !errors.isEmpty()) {
            warning = "No endpoint was added: " + String.join("; ", errors);
        }

        loggerMaker.info("Successfully saved imported data to database", LoggerMaker.LogDb.DASHBOARD);
    }
}
