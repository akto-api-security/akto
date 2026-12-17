package com.akto.metrics;

import com.mongodb.connection.ServerId;
import com.mongodb.event.ConnectionCheckOutFailedEvent;
import com.mongodb.event.ConnectionCheckOutStartedEvent;
import com.mongodb.event.ConnectionCheckedOutEvent;
import com.mongodb.event.ConnectionPoolClosedEvent;
import com.mongodb.event.ConnectionPoolCreatedEvent;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.binder.mongodb.MongoMetricsConnectionPoolListener;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Adds checkout latency and failures to Micrometer's pool size, checked-out and queue gauges. */
public final class DashboardMongoPoolMetrics extends MongoMetricsConnectionPoolListener {
    private final MeterRegistry registry;
    private final ConcurrentMap<ServerId, PoolMeters> pools = new ConcurrentHashMap<>();
    // The synchronous 4.2 driver delivers start and completion on the calling thread.
    private final ThreadLocal<Timer.Sample> checkout = new ThreadLocal<>();

    public DashboardMongoPoolMetrics(MeterRegistry registry) {
        super(registry, DashboardMongoPoolMetrics::tags);
        this.registry = registry;
    }

    private static Tags tags(ConnectionPoolCreatedEvent event) {
        return Tags.of("server.address", event.getServerId().getAddress().toString());
    }

    @Override
    public void connectionPoolCreated(ConnectionPoolCreatedEvent event) {
        super.connectionPoolCreated(event);
        pools.put(event.getServerId(), new PoolMeters(registry, tags(event)));
    }

    @Override
    public void connectionCheckOutStarted(ConnectionCheckOutStartedEvent event) {
        super.connectionCheckOutStarted(event);
        checkout.set(Timer.start(registry));
    }

    @Override
    public void connectionCheckedOut(ConnectionCheckedOutEvent event) {
        super.connectionCheckedOut(event);
        finish(event.getConnectionId().getServerId(), false);
    }

    @Override
    public void connectionCheckOutFailed(ConnectionCheckOutFailedEvent event) {
        super.connectionCheckOutFailed(event);
        finish(event.getServerId(), true);
    }

    private void finish(ServerId server, boolean failed) {
        Timer.Sample sample = checkout.get();
        checkout.remove();
        PoolMeters meters = pools.get(server);
        if (meters == null) return;
        if (failed) meters.failures.increment();
        if (sample != null) sample.stop(meters.duration);
    }

    @Override
    public void connectionPoolClosed(ConnectionPoolClosedEvent event) {
        super.connectionPoolClosed(event);
        PoolMeters meters = pools.remove(event.getServerId());
        if (meters != null) {
            registry.remove(meters.duration);
            registry.remove(meters.failures);
        }
    }

    private static final class PoolMeters {
        final Timer duration;
        final Counter failures;

        PoolMeters(MeterRegistry registry, Tags tags) {
            duration = Timer.builder("mongodb.driver.pool.checkout")
                    .description("Time to acquire a MongoDB connection, including connection setup and failed attempts")
                    .tags(tags)
                    .serviceLevelObjectives(Duration.ofMillis(1), Duration.ofMillis(10), Duration.ofMillis(100),
                            Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofSeconds(5),
                            Duration.ofSeconds(10), Duration.ofSeconds(30))
                    .register(registry);
            failures = registry.counter("mongodb.driver.pool.checkoutfailed", tags);
        }
    }
}
