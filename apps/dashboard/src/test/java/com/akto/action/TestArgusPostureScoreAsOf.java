package com.akto.action;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.ArrayList;
import java.util.List;

import org.junit.Before;
import org.junit.Test;

import com.akto.MongoBasedTest;
import com.akto.dao.AgenticPostureScoreHistoryDao;
import com.akto.dao.context.Context;
import com.akto.dto.AgenticPostureScoreHistory;
import com.akto.service.posture.ArgusPostureService;
import com.mongodb.BasicDBObject;

public class TestArgusPostureScoreAsOf extends MongoBasedTest {

    private static final int HOUR = 3600;
    private static final int DAY = 24 * HOUR;
    // Hourly scores for 40 days (960 rows, more than the 500 the trend reads); the score is the hour's index
    private static final int FIRST = 1_790_000_000;
    private static final int ROWS = 40 * 24;

    @Before
    public void setup() {
        Context.accountId.set(ACCOUNT_ID);
        AgenticPostureScoreHistoryDao.instance.deleteAll(new BasicDBObject());
        List<AgenticPostureScoreHistory> rows = new ArrayList<>();
        for (int i = 0; i < ROWS; i++) rows.add(new AgenticPostureScoreHistory(i, 3, 0, FIRST + i * HOUR));
        AgenticPostureScoreHistoryDao.instance.insertMany(rows);
    }

    private static BasicDBObject scoreAt(int asOf) {
        return ArgusPostureAction.fetchPostureScoreAsOf(new ArgusPostureService(), asOf);
    }

    @Test
    public void theScoreIsTheLastOneBeforeTheGivenTime() {
        int asOf = FIRST + 20 * DAY + 30 * 60;  // half past hour 480
        BasicDBObject score = scoreAt(asOf);
        assertEquals(480L, score.get("value"));
        assertEquals(7L * 24, score.get("delta"));   // vs the score 7 days before it
    }

    @Test
    public void theScoreAtTheEndOfTheWindowIsUsedEvenWithMoreThan500Rows() {
        BasicDBObject score = scoreAt(FIRST + ROWS * HOUR);
        assertEquals((long) (ROWS - 1), score.get("value"));
        List<?> trend = (List<?>) score.get("trend");
        assertEquals(500, trend.size());
        assertEquals((double) (ROWS - 1), trend.get(trend.size() - 1));   // oldest first, newest last
    }

    @Test
    public void noScoreBeforeScoringStarted() {
        BasicDBObject score = scoreAt(FIRST - DAY);
        assertNull(score.get("value"));
        assertNull(score.get("delta"));
    }
}
