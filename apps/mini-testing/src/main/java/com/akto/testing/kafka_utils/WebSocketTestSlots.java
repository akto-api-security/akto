package com.akto.testing.kafka_utils;

import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * WebSocket tests of one collection (one server) run one at a time by default, as the legacy path runs them,
 * so a broadcast server's frames for one test's connection never land in another test's reply. HTTP tests
 * are not limited. AKTO_WS_ALLOW_PARALLEL_TESTS=true drops the limit for servers that keep each connection
 * private, so WebSocket tests run as many at once as the run's concurrency.
 */
final class WebSocketTestSlots {

    static final boolean ALLOW_PARALLEL = Boolean.parseBoolean(System.getenv("AKTO_WS_ALLOW_PARALLEL_TESTS"));

    private static final Map<Integer, Semaphore> slots = new ConcurrentHashMap<>();

    private WebSocketTestSlots() {
    }

    /** Runs the test; a WebSocket one first waits for its collection to be free (the wait counts toward the test's timeout). */
    static <T> T run(boolean webSocket, int apiCollectionId, Callable<T> test) throws Exception {
        if (!webSocket || ALLOW_PARALLEL) {
            return test.call();
        }
        Semaphore collectionSlot = slots.computeIfAbsent(apiCollectionId, k -> new Semaphore(1, true));
        collectionSlot.acquire();
        try {
            return test.call();
        } finally {
            collectionSlot.release();
        }
    }
}
