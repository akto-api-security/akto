package com.akto.hybrid_parsers;

import com.akto.data_actor.ClientActor;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

final class AwsNhiDiscovery {
    private static final Set<String> FIELDS = new HashSet<>(Arrays.asList((
            "provider evidence bindings gatewayArn targetId runtimeArn scope mcpHost owner ownerTag declaredCreator " +
            "knowledgeBase dataSources bucketArn kmsKeyArn vectorStore collectionArn secretReferences managedPolicyArns " +
            "identityStatements policyOwners policySecretReferences policy effect actions resources conditionKeys " +
            "excludesResources excludedActions principals excludedPrincipals arn storage secretArn inspection secretOwner " +
            "secretOwnerTag declaredCredentialType credentialTypeTag declaredExpiry accessTokenExpiresAt expirySource rotationEnabled lastRotated nextRotation " +
            "secretLastAccessed secretPolicy versionCount currentVersionCreated grantType credentialType credentialTypeSource " +
            "credentialSource vendor secretPurpose createdAt updatedAt resourceType resourceName foundationModel executionRoleArn " +
            "ownership creator principal eventName time gateways gateway gatewayRole gatewayOwner inboundAuth gatewayPolicy " +
            "gatewayIdentity alias selectors gatewayTargets target targetType connectorId status tools serviceHost authentication " +
            "functionArn functionOwnership invocationPolicy remoteMcpServers host name actionGroups id state agentVersion executor " +
            "functions runtimeIdentity runtimePolicy discoveryWarnings credentialExpiry credentialStatus keyIdSuffix lastUsedService lastUsedAt").split(" ")));

    private static JsonElement project(JsonElement input, int depth) {
        if (depth > 12) throw new IllegalArgumentException("AWS metadata too deep");
        if (input.isJsonArray()) {
            JsonArray items = new JsonArray();
            for (JsonElement item : input.getAsJsonArray()) items.add(project(item, depth + 1));
            return items;
        }
        if (!input.isJsonObject()) return input;
        JsonObject result = new JsonObject();
        input.getAsJsonObject().entrySet().forEach(e -> {
            if (FIELDS.contains(e.getKey())) result.add(e.getKey(), project(e.getValue(), depth + 1));
        });
        return result;
    }

    private static String text(JsonObject object, String field) {
        JsonElement value = object.get(field);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }

    static void ingest(ClientActor client, int collectionId, Map<String, String> tags, String payload, int observedAt) throws Exception {
        if (payload == null || payload.length() > 1000000) throw new IllegalArgumentException("Invalid discovery payload");
        JsonObject root = JsonParser.parseString(payload).getAsJsonObject();
        String arn = tags.get("bedrock-identity-arn");
        String account = tags.get("account-id");
        String region = tags.get("region");
        String location = region + ":" + account + ":";
        boolean iamUser = "IAM_USER".equals(text(root, "resourceType"));
        boolean classic = iamUser || "AGENT".equals(text(root, "resourceType"));
        String expected = iamUser ? "arn:aws:iam::" + account + ":user/"
                : "arn:aws:" + (classic ? "bedrock:" : "bedrock-agentcore:") + location;
        if (!root.has("nhiSchemaVersion") || root.get("nhiSchemaVersion").getAsInt() != 1 || arn == null
                || account == null || !account.matches("[0-9]{12}") || region == null || !region.matches("[a-z0-9-]+")
                || !arn.startsWith(expected)) {
            throw new IllegalArgumentException("Invalid discovery resource");
        }
        JsonObject discovery = project(root, 0).getAsJsonObject();
        discovery.addProperty("resourceArn", arn);
        discovery.addProperty("collectionId", collectionId);
        discovery.addProperty("observedAt", observedAt);
        JsonArray rows = new JsonArray();
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (JsonElement element : root.getAsJsonArray("nhiIdentities")) {
            if (!element.isJsonObject()) continue;
            JsonObject row = element.getAsJsonObject();
            String source = text(row, "source");
            String name = source.substring(Math.max(source.lastIndexOf('/'), source.lastIndexOf(':')) + 1);
            if (!arn.equals(text(row, "deviceId")) || name.isEmpty() || !row.has("metadata") || !row.get("metadata").isJsonObject()
                    || !row.has("identityType")) continue;
            String principal = text(row.getAsJsonObject("metadata"), "principal");
            String type = text(row, "identityType");
            boolean linkedUser = !iamUser && principal.startsWith("arn:aws:iam::" + account + ":user/")
                    && principal.matches("arn:aws:iam::[0-9]{12}:user/[A-Za-z0-9_+=,.@/-]+");
            if (linkedUser) {
                if ("IAM user".equals(type)) {
                    if (!source.equals(principal)) continue;
                } else if (!("IAM access key".equals(type) || "Bedrock API key".equals(type))
                        || !source.startsWith(principal + "#") || !source.substring(principal.length() + 1).matches("[0-9a-f]{64}")) continue;
            } else if (iamUser) {
                if (!source.equals(arn) && !(source.startsWith(arn + "#") && source.substring(arn.length() + 1).matches("[0-9a-f]{64}"))) continue;
            } else if (!source.startsWith("arn:aws:iam::" + account + ":role/")
                    && !source.startsWith("arn:aws:bedrock-agentcore:" + location)) continue;
            JsonObject meta = project(row.get("metadata"), 0).getAsJsonObject();
            meta.addProperty("hashKind", "AWS_RESOURCE_ARN");
            meta.addProperty("accountId", account);
            meta.addProperty("region", region);
            meta.addProperty("observedAt", observedAt);
            meta.add("discoveryWarnings", discovery.get("discoveryWarnings"));
            JsonObject identity = new JsonObject();
            identity.addProperty("deviceId", arn);
            identity.addProperty("source", source);
            if ((iamUser && !source.equals(arn)) || (linkedUser && !source.equals(principal))) {
                String suffix = text(meta, "keyIdSuffix");
                if (!suffix.matches("[A-Za-z0-9]{4}")) continue;
                name = "Key ID …" + suffix;
                String expiry = text(meta, "credentialExpiry");
                if (!expiry.isEmpty()) {
                    try {
                        long seconds = Instant.parse(expiry).getEpochSecond();
                        if (seconds > 0 && seconds <= Integer.MAX_VALUE) identity.addProperty("expiryDate", seconds);
                    } catch (DateTimeParseException invalidExpiry) {
                        meta.remove("credentialExpiry");
                    }
                }
            }
            identity.addProperty("identityName", name);
            identity.addProperty("identityType", text(row, "identityType"));
            identity.addProperty("sourceType", classic ? "AWS_BEDROCK" : "AWS_AGENTCORE");
            identity.addProperty("hash", String.format("%064x", new BigInteger(1, digest.digest(source.getBytes(StandardCharsets.UTF_8)))));
            identity.addProperty("agentCollectionId", collectionId);
            identity.addProperty("contextSource", "AGENTIC");
            String host = text(row, "mcpServerHost");
            identity.addProperty("usedFor", host.isEmpty() ? "AI_AGENT" : "MCP_SERVER");
            if (!host.isEmpty()) identity.addProperty("mcpServerHost", host);
            identity.add("metadata", meta);
            rows.add(identity);
        }
        client.upsertNhiIdentities(rows, discovery);
    }
}
