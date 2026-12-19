package com.akto.action;

import com.akto.dao.GuardrailTranslationDao;
import com.akto.dao.context.Context;
import com.opensymphony.xwork2.ActionSupport;
import lombok.Getter;
import lombok.Setter;
import org.bson.types.ObjectId;

public class GuardrailTranslationAction extends ActionSupport {
    @Setter private String accountId;
    @Setter private String policyId;
    @Setter private String messageHash;
    @Setter private String language;
    @Getter @Setter private String translatedMessage;

    private boolean validKey() {
        Integer account = Context.accountId.get();
        return account != null && account.toString().equals(accountId)
                && policyId != null && ObjectId.isValid(policyId)
                && messageHash != null && messageHash.matches("[0-9a-f]{64}")
                && language != null && language.matches("[a-z]{2}");
    }

    public String fetch() {
        if (!validKey()) return "ERROR";
        translatedMessage = GuardrailTranslationDao.instance.fetchTranslation(
                new ObjectId(policyId), messageHash, language);
        return "SUCCESS";
    }

    public String save() {
        if (!validKey() || translatedMessage == null || translatedMessage.trim().isEmpty()) return "ERROR";
        GuardrailTranslationDao.instance.saveTranslation(
                new ObjectId(policyId), messageHash, language, translatedMessage);
        return "SUCCESS";
    }
}
