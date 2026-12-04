package com.akto.utils.endpoint_vuln;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Before;
import org.junit.Test;

import com.akto.dao.context.Context;
import com.akto.dao.monitoring.AppAiClassificationDao;
import com.akto.dto.monitoring.AppAiClassification;
import com.akto.utils.MongoBasedTest;

public class AiAppFilterTest extends MongoBasedTest {

    @Before
    public void setUp() {
        Context.accountId.set(ACCOUNT_ID);
        AppAiClassificationDao.instance.getMCollection().drop();
    }

    private static List<String[]> apps(String... nameVersionBundle) {
        List<String[]> apps = new ArrayList<>();
        for (int i = 0; i < nameVersionBundle.length; i += 3) {
            apps.add(new String[]{nameVersionBundle[i], nameVersionBundle[i + 1], nameVersionBundle[i + 2]});
        }
        return apps;
    }

    private static void list(String key, boolean ai) {
        AppAiClassificationDao.instance.getMCollection().insertOne(new AppAiClassification(key, ai, "manual", 1));
    }

    @Test
    public void aiApps_appOnTheDefaultList_counts() {
        List<String[]> ai = AiAppFilter.aiApps(apps("Claude", "5.0", "com.anthropic.claudefordesktop", "Cursor", "3.2", ""));

        assertEquals(2, ai.size());
    }

    @Test
    public void aiApps_appNotOnAnyList_isNotAi() {
        List<String[]> ai = AiAppFilter.aiApps(apps("Raycast", "2.13", "", "Windows App", "2.0", "", "Google Chrome", "130", ""));

        assertTrue(ai.isEmpty());
    }

    @Test
    public void aiApps_nameAddedToTheCollection_counts() {
        list("raycast", true);

        List<String[]> ai = AiAppFilter.aiApps(apps("Raycast", "2.13", "", "Raycast", "2.15", "", "Warp", "1.0", ""));

        assertEquals(2, ai.size());
        assertEquals("2.13", ai.get(0)[1]);
        assertEquals("2.15", ai.get(1)[1]);
    }

    @Test
    public void aiApps_nameListedAsNotAi_isNotAi() {
        list("warp", false);

        assertTrue(AiAppFilter.aiApps(apps("Warp", "1.0", "")).isEmpty());
    }

    @Test
    public void aiApps_collectionNameIsMatchedTheWayTheCatalogNormalizesIt() {
        list("raycast", true);

        assertEquals(1, AiAppFilter.aiApps(apps("Raycast (64-bit)", "2.13", "")).size());
    }

    @Test
    public void aiApps_noAppsAtAll_isEmpty() {
        assertTrue(AiAppFilter.aiApps(new ArrayList<>()).isEmpty());
    }
}
