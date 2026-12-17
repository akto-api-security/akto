package com.akto.metrics;

import com.akto.DaoInit;
import com.akto.MongoBasedTest;
import com.akto.dao.ApiCollectionsDao;
import com.akto.dao.CodeAnalysisApiInfoDao;
import com.akto.dao.CodeAnalysisCollectionDao;
import com.akto.dao.MCollection;
import com.akto.dto.CodeAnalysisApiInfo;
import com.akto.dto.CodeAnalysisCollection;
import com.mongodb.ConnectionString;
import com.mongodb.ReadPreference;
import com.mongodb.WriteConcern;
import com.mongodb.client.MongoClient;
import com.mongodb.client.model.Filters;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.bson.types.ObjectId;
import org.junit.Test;

import java.util.Collections;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class DashboardMongoCheckoutIntegrationTest extends MongoBasedTest {
    @Test
    public void recordsActualCheckoutsWhileResolvingCodeAnalysisCounts() {
        CodeAnalysisCollection collection = new CodeAnalysisCollection("example", "src", 42);
        collection.setId(new ObjectId());
        CodeAnalysisCollectionDao.instance.insertOne(collection);
        CodeAnalysisApiInfo.CodeAnalysisApiInfoKey key =
                new CodeAnalysisApiInfo.CodeAnalysisApiInfoKey(collection.getId(), "GET", "/example");
        CodeAnalysisApiInfoDao.instance.insertOne(new CodeAnalysisApiInfo(key, null, 1, 1));

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MongoClient previous = MCollection.clients[0];
        try {
            DaoInit.init(new ConnectionString("mongodb://localhost:27019"), ReadPreference.primary(),
                    WriteConcern.ACKNOWLEDGED, new DashboardMongoPoolMetrics(registry));
            Map<Integer, Integer> counts = ApiCollectionsDao.dashboardReads
                    .buildEndpointsCountToApiCollectionMapOptimized(Filters.empty(), Collections.emptyList());
            assertEquals(Integer.valueOf(1), counts.get(42));
            assertTrue(registry.get("mongodb.driver.pool.checkout").timer().count() >= 2);
            assertEquals(0, registry.get("mongodb.driver.pool.waitqueuesize").gauge().value(), 0);
        } finally {
            MongoClient client = MCollection.clients[0];
            MCollection.clients[0] = previous;
            if (client != previous) client.close();
            registry.close();
        }
    }
}
