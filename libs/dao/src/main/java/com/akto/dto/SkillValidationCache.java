package com.akto.dto;

import java.util.Date;
import java.util.Map;

/**
 * The LLM's assessment of one skill, shared by all accounts: the same prompt gets the same reply, so a
 * skill already assessed for any account is not sent to the LLM again.
 */
public class SkillValidationCache {

    public static final String RESPONSE = "response";
    public static final String MODEL = "model";
    public static final String CREATED_AT = "createdAt";
    public static final String EXPIRES_AT = "expiresAt";

    private String id; // sha256 hex of the prompt (and the cache version)
    private Map<String, Object> response; // the LLM's parsed JSON object
    private String model; // the model that answered; a reply from any other model is not served
    private int createdAt;
    private Date expiresAt; // Mongo's TTL index deletes the row after this, so a wrong reply does not last

    public SkillValidationCache() {
    }

    public SkillValidationCache(String id, Map<String, Object> response, String model, int createdAt, Date expiresAt) {
        this.id = id;
        this.response = response;
        this.model = model;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public Map<String, Object> getResponse() {
        return response;
    }

    public void setResponse(Map<String, Object> response) {
        this.response = response;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public int getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(int createdAt) {
        this.createdAt = createdAt;
    }

    public Date getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Date expiresAt) {
        this.expiresAt = expiresAt;
    }
}
