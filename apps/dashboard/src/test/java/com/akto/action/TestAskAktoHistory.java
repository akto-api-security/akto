package com.akto.action;

import com.akto.MongoBasedTest;
import com.akto.dao.context.Context;
import com.akto.dao.testing.AgentConversationDao;
import com.akto.dto.testing.GenericAgentConversation;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import java.util.Collections;
import java.util.List;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class TestAskAktoHistory extends MongoBasedTest {
    @Before
    public void setUp() {
        Context.accountId.set(ACCOUNT_ID);
        Context.contextSource.set(CONTEXT_SOURCE.ENDPOINT);
        AgentConversationDao.instance.getMCollection().deleteMany(Filters.in(
                GenericAgentConversation._CONVERSATION_ID, "qa-ask-first", "qa-ask-second", "qa-ask-another-user"));
    }

    private void turn(String id, String prompt, int time, int user) {
        AgentConversationDao.instance.insertOne(new GenericAgentConversation(
                "Generated " + id, "qa-ask-" + id, prompt, "Reply", null, time, time, 1, 0, 0,
                GenericAgentConversation.ConversationType.ASK_AKTO, "ENDPOINT", user));
    }

    private BasicDBObject search(String query, int skip) {
        McpAgentAction action = new McpAgentAction();
        action.setLimit(1);
        action.setSkip(skip);
        action.setIncludeMessages(false);
        action.setSearchQuery(query);
        action.setUserIds(Collections.singletonList(17));
        assertEquals("SUCCESS", action.fetchHistory());
        return action.getResponse();
    }

    @Test
    public void searchesDisplayedPromptAndTitleWithoutDroppingTurnsOrChangingTotals() {
        turn("first", "Which [tools]?", 1, 17);
        turn("second", "Other [tools]?", 2, 17);
        turn("first", "Show more", 3, 17);
        turn("another-user", "Which [tools]?", 4, 18);
        BasicDBObject page = search("[TOOLS]?", 0);
        assertEquals(2, page.getInt("total"));
        BasicDBObject row = (BasicDBObject) ((List<?>) page.get("history")).get(0);
        assertEquals("Which [tools]?", row.getString("firstPrompt"));
        assertEquals(2, row.getInt("turns"));
        assertEquals(3, row.getInt("lastUpdatedAt"));
        assertEquals(2, search("[tools]?", 1).getInt("total"));
        assertEquals(1, search("Generated first", 0).getInt("total"));
        assertEquals(0, search("Show more", 0).getInt("total"));
        assertEquals(0, search(".*", 0).getInt("total"));
    }
}
