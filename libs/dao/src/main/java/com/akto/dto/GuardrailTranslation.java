package com.akto.dto;

import lombok.Getter;
import lombok.Setter;
import org.bson.types.ObjectId;

import java.util.Date;
import java.util.Map;

@Getter
@Setter
public class GuardrailTranslation {
    private ObjectId policyId;
    private String messageHash;
    private Map<String, String> translations;
    private Date createdAt;
}
