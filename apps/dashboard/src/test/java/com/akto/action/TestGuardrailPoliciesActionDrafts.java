package com.akto.action;

import com.akto.MongoBasedTest;
import com.akto.dao.GuardrailPoliciesDao;
import com.akto.dao.GuardrailPolicyDraftsDao;
import com.akto.dao.context.Context;
import com.akto.dto.GuardrailPolicies;
import com.akto.dto.User;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import org.bson.types.ObjectId;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class TestGuardrailPoliciesActionDrafts extends MongoBasedTest {

    @Before
    public void reset() {
        clearState();
        Context.accountId.set(ACCOUNT_ID);
        Context.contextSource.set(CONTEXT_SOURCE.AGENTIC);
    }

    @After
    public void cleanUp() {
        clearState();
    }

    private static void clearState() {
        GuardrailPoliciesDao.instance.getMCollection().drop();
        GuardrailPolicyDraftsDao.instance.getMCollection().drop();
        Context.userId.remove();
        Context.contextSource.remove();
    }

    private static GuardrailPoliciesAction actionWithUser() {
        GuardrailPoliciesAction action = new GuardrailPoliciesAction();
        Map<String, Object> session = new HashMap<>();
        User user = new User();
        user.setLogin("tester@akto.io");
        user.setId(42);
        session.put("user", user);
        action.setSession(session);
        return action;
    }

    private static GuardrailPolicies basePolicy(String name) {
        GuardrailPolicies policy = new GuardrailPolicies();
        policy.setName(name);
        policy.setBlockedMessage("blocked");
        policy.setSeverity("MEDIUM");
        policy.setActive(true);
        policy.setApplyToAllServers(true);
        policy.setApplyOnRequest(true);
        return policy;
    }

    @Test
    public void malformedDraftHexIdRejectsBeforePolicyWrite() {
        GuardrailPoliciesAction action = actionWithUser();
        action.setPolicy(basePolicy("from-malformed-draft"));
        action.setDraftHexId("not-an-object-id");

        String result = action.createGuardrailPolicy();

        assertEquals("ERROR", result);
        assertEquals(0, GuardrailPoliciesDao.instance.getMCollection().countDocuments(new BasicDBObject()));
    }

    @Test
    public void draftReplaceClearsOmittedDetector() {
        ObjectId draftId = new ObjectId();
        GuardrailPolicies stored = basePolicy("draft-with-llm");
        stored.setId(draftId);
        stored.setActive(false);
        stored.setContextSource(CONTEXT_SOURCE.AGENTIC);
        GuardrailPolicies.LLMRule rule = new GuardrailPolicies.LLMRule(true, "block pricing", 0.5);
        stored.setLlmRule(rule);
        stored.setExpireAt(GuardrailPolicyDraftsDao.expireAtFromNow());
        GuardrailPolicyDraftsDao.instance.getMCollection().insertOne(stored);

        GuardrailPoliciesAction action = actionWithUser();
        GuardrailPolicies next = basePolicy("draft-with-llm");
        next.setActive(false);
        next.setLlmRule(null); // toggled off — must not survive replaceOne
        action.setPolicy(next);
        action.setHexId(draftId.toHexString());

        assertEquals("SUCCESS", action.saveGuardrailPolicyDraft());

        GuardrailPolicies reloaded = GuardrailPolicyDraftsDao.instance.findOne(Filters.eq("_id", draftId));
        assertNotNull(reloaded);
        assertNull("Toggled-off llmRule must be cleared from the draft", reloaded.getLlmRule());
    }

    @Test
    public void draftUpdateWithoutMatchingIdReturnsNotFound() {
        GuardrailPoliciesAction action = actionWithUser();
        action.setPolicy(basePolicy("missing-draft"));
        action.setHexId(new ObjectId().toHexString());

        assertEquals("ERROR", action.saveGuardrailPolicyDraft());
        assertEquals(0, GuardrailPolicyDraftsDao.instance.getMCollection().countDocuments(new BasicDBObject()));
    }

    @Test
    public void publishDeletesAuthorizedDraft() {
        ObjectId draftId = new ObjectId();
        GuardrailPolicies draft = basePolicy("publish-me");
        draft.setId(draftId);
        draft.setActive(false);
        draft.setContextSource(CONTEXT_SOURCE.AGENTIC);
        draft.setExpireAt(GuardrailPolicyDraftsDao.expireAtFromNow());
        GuardrailPolicyDraftsDao.instance.getMCollection().insertOne(draft);

        GuardrailPoliciesAction action = actionWithUser();
        action.setPolicy(basePolicy("publish-me"));
        action.setDraftHexId(draftId.toHexString());

        assertEquals("SUCCESS", action.createGuardrailPolicy());
        assertEquals(1, GuardrailPoliciesDao.instance.getMCollection().countDocuments(new BasicDBObject()));
        assertEquals(0, GuardrailPolicyDraftsDao.instance.getMCollection().countDocuments(new BasicDBObject()));
    }

    @Test
    public void outOfScopeDraftIsNotVisibleToRestrictedTargets() {
        // Mirrors the visibility check validateDraftManageAccess uses when RBAC is on.
        GuardrailPolicies draft = basePolicy("other-team");
        draft.setApplyToAllServers(false);
        draft.setSelectedMcpServers(Collections.singletonList("team-b-server"));

        Set<String> teamA = new HashSet<>();
        teamA.add("team-a-server");

        assertFalse(GuardrailPoliciesAction.isVisibleToScope(draft, teamA));

        Set<String> teamB = new HashSet<>();
        teamB.add("team-b-server");
        assertTrue(GuardrailPoliciesAction.isVisibleToScope(draft, teamB));
    }
}
