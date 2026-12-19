package com.akto.action.skill_validation_v3;

import com.akto.action.SkillValidationV2Action;
import com.akto.dao.CheckedSkillDao;
import com.akto.dao.SkillValidationCacheDao;
import com.akto.dao.context.Context;
import com.akto.data_actor.DbLayer;
import com.akto.utils.MongoBasedTest;
import com.mongodb.client.model.Filters;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;

/** Which skills of a device without the agent still need their text, against embedded Mongo. */
public class CheckedSkillTest extends MongoBasedTest {

    @Before
    public void clean() {
        Context.accountId.set(ACCOUNT_ID);
        CheckedSkillDao.instance.getMCollection().deleteMany(Filters.empty());
        SkillValidationCacheDao.instance.getMCollection().deleteMany(Filters.empty());
    }

    private static List<String> unchecked(String... keys) {
        SkillValidationV2Action action = new SkillValidationV2Action();
        action.setSkillKeys(Arrays.asList(keys));
        assertEquals("SUCCESS", action.findUncheckedSkills());
        return action.getSkillKeys();
    }

    @Test
    public void onlyUncheckedKeysComeBack_perAccount() {
        DbLayer.markSkillChecked("a", 60);
        DbLayer.markSkillChecked("a", 60); // again, e.g. by two jobs

        assertEquals(Arrays.asList("b", "c"), unchecked("b", "a", "c"));
        Context.accountId.set(ACCOUNT_ID + 1);
        assertEquals(Collections.singletonList("a"), unchecked("a"));
    }

    /** The reply comes from the validation cache, so no LLM is called. */
    @Test
    public void aSkillIsRememberedOnceItWasValidated() {
        Map<String, Object> reply = new HashMap<>();
        reply.put("tags", Collections.emptyList());
        reply.put("malicious", Collections.singletonMap("isMalicious", false));
        SkillValidationEngine.Request request = new SkillValidationEngine.Request("pdf", "", "text", "", null,
                SkillValidationV2Action.NO_FILES, null, "test");
        DbLayer.saveSkillValidationCache(SkillValidationEngine.cacheKey(SkillValidationEngine.prepare(request).prompt),
                reply, SkillValidationEngine.currentModel(), 60);

        assertEquals("SUCCESS", validate("text", "known"));
        assertEquals("ERROR", validate("", "no text"));
        assertEquals(Collections.singletonList("no text"), unchecked("known", "no text"));
    }

    private static String validate(String content, String key) {
        SkillValidationV2Action action = new SkillValidationV2Action();
        action.setSkillName("pdf");
        action.setSkillContent(content);
        action.setSkillKey(key);
        return action.validateAndReportSkillV2();
    }

    @Test
    public void tooManyKeysAreRefused() {
        SkillValidationV2Action action = new SkillValidationV2Action();
        action.setSkillKeys(Collections.nCopies(10_001, "k"));
        assertEquals("ERROR", action.findUncheckedSkills());
    }
}
