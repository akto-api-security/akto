package com.akto.testing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.akto.dao.context.Context;
import com.akto.dto.ApiInfo;
import com.akto.dto.test_editor.TestConfig;
import com.akto.dto.testing.TestingRunConfig;
import com.akto.dto.testing.TestingRunResult;
import com.akto.dto.testing.TestingRunResultSummary;
import com.akto.dto.type.URLMethods;
import com.akto.store.TestingUtil;
import com.akto.testing.kafka_utils.TestingConfigurations;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bson.types.ObjectId;
import org.junit.Test;

/**
 * Legacy mode runs many API threads at once. Each test must get its own log list: with one run-wide list,
 * persisting it while other threads appended threw ConcurrentModificationException and the result was dropped.
 */
public class LegacyTestLogsIsolationTest {

    private static final int THREADS = 50;
    private static final int LOGS_PER_TEST = 200;

    static class StubExecutor extends TestExecutor {
        // identity, not equals: two different lists with the same content are still two lists
        final Set<List<TestingRunResult.TestLog>> listsSeen = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
        final List<TestingRunResult> recorded = Collections.synchronizedList(new ArrayList<>());

        @Override
        public TestingRunResult runTestNew(ApiInfo.ApiInfoKey apiInfoKey, ObjectId testRunId, TestingUtil testingUtil,
                ObjectId testRunResultSummaryId, TestConfig testConfig, TestingRunConfig testingRunConfig, boolean debug,
                List<TestingRunResult.TestLog> testLogs, String message) {
            listsSeen.add(testLogs);
            for (int i = 0; i < LOGS_PER_TEST; i++) {
                testLogs.add(new TestingRunResult.TestLog(TestingRunResult.TestLogType.ERROR, apiInfoKey.getUrl() + " " + i));
                Thread.yield();
            }
            TestingRunResult result = new TestingRunResult();
            result.setApiInfoKey(apiInfoKey);
            result.setTestLogs(testLogs);
            return result;
        }

        // same iteration as the real method, without writing to a log store
        @Override
        public void persistTestLogsToDb(List<TestingRunResult.TestLog> testLogs) {
            for (TestingRunResult.TestLog testLog : testLogs) {
                assertNotNull(testLog);
                Thread.yield();
            }
        }

        @Override
        public void insertResultsAndMakeIssues(List<TestingRunResult> testingRunResults, ObjectId testRunResultSummaryId) {
            recorded.addAll(testingRunResults);
        }
    }

    @Test
    public void concurrentLegacyTestsKeepTheirOwnLogsAndAreAllRecorded() throws Exception {
        Context.accountId.set(1_000_000);
        TestingRunResultSummary summary = new TestingRunResultSummary();
        summary.setStartTimestamp(Context.now());
        TestExecutor.initRunDeadline(summary, 3600);

        StubExecutor executor = new StubExecutor();
        Method executeLegacyTesting = TestExecutor.class.getDeclaredMethod("executeLegacyTesting",
                ApiInfo.ApiInfoKey.class, ObjectId.class, List.class, TestConfig.class, AtomicBoolean.class);
        executeLegacyTesting.setAccessible(true);
        TestingConfigurations.getInstance();

        ObjectId summaryId = new ObjectId();
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<TestingRunResult>> futures = new ArrayList<>();
        for (int t = 0; t < THREADS; t++) {
            ApiInfo.ApiInfoKey apiInfoKey = new ApiInfo.ApiInfoKey(1, "/api/" + t, URLMethods.Method.GET);
            futures.add(pool.submit(() -> {
                Context.accountId.set(1_000_000);
                start.await();
                return (TestingRunResult) executeLegacyTesting.invoke(executor, apiInfoKey, summaryId,
                        Collections.singletonList("{}"), null, new AtomicBoolean(false));
            }));
        }
        start.countDown();

        for (Future<TestingRunResult> future : futures) {
            TestingRunResult result = future.get();
            assertNotNull("a legacy test result was dropped", result);
            assertEquals(LOGS_PER_TEST, result.getTestLogs().size());
            String url = result.getApiInfoKey().getUrl();
            for (TestingRunResult.TestLog log : result.getTestLogs()) {
                assertTrue("result carries another test's logs", log.getMessage().startsWith(url + " "));
            }
        }
        pool.shutdown();

        assertEquals(THREADS, executor.recorded.size());
        assertEquals("every test must get its own log list", THREADS, executor.listsSeen.size());
    }
}
