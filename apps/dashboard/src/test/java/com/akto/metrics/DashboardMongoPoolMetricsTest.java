package com.akto.metrics;

import com.mongodb.ServerAddress;
import com.mongodb.connection.ClusterId;
import com.mongodb.connection.ConnectionId;
import com.mongodb.connection.ConnectionPoolSettings;
import com.mongodb.connection.ServerId;
import com.mongodb.event.ConnectionCheckOutFailedEvent;
import com.mongodb.event.ConnectionCheckOutStartedEvent;
import com.mongodb.event.ConnectionCheckedInEvent;
import com.mongodb.event.ConnectionCheckedOutEvent;
import com.mongodb.event.ConnectionCreatedEvent;
import com.mongodb.event.ConnectionPoolClosedEvent;
import com.mongodb.event.ConnectionPoolCreatedEvent;
import io.micrometer.core.instrument.MockClock;
import io.micrometer.prometheus.PrometheusConfig;
import io.micrometer.prometheus.PrometheusMeterRegistry;
import io.prometheus.client.CollectorRegistry;
import org.junit.Test;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class DashboardMongoPoolMetricsTest {
    @Test
    public void recordsCheckoutTimeAndFailuresAndRemovesClosedPools() {
        MockClock clock = new MockClock();
        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(
                PrometheusConfig.DEFAULT, new CollectorRegistry(), clock);
        try {
            DashboardMongoPoolMetrics listener = new DashboardMongoPoolMetrics(registry);
            ServerId server = new ServerId(new ClusterId(), new ServerAddress("mongo1", 27017));
            ConnectionId connection = new ConnectionId(server);
            listener.connectionPoolCreated(new ConnectionPoolCreatedEvent(server, ConnectionPoolSettings.builder().build()));
            listener.connectionCheckOutStarted(new ConnectionCheckOutStartedEvent(server));
            assertEquals(1, registry.get("mongodb.driver.pool.waitqueuesize").gauge().value(), 0);
            clock.add(Duration.ofMillis(20));
            listener.connectionCreated(new ConnectionCreatedEvent(connection));
            listener.connectionCheckedOut(new ConnectionCheckedOutEvent(connection));
            assertEquals(1, registry.get("mongodb.driver.pool.checkedout").gauge().value(), 0);
            assertEquals(1, registry.get("mongodb.driver.pool.size").gauge().value(), 0);
            clock.add(Duration.ofSeconds(3));
            listener.connectionCheckedIn(new ConnectionCheckedInEvent(connection));
            listener.connectionCheckOutStarted(new ConnectionCheckOutStartedEvent(server));
            clock.add(Duration.ofMillis(500));
            listener.connectionCheckOutFailed(new ConnectionCheckOutFailedEvent(server, ConnectionCheckOutFailedEvent.Reason.TIMEOUT));

            assertEquals(0, registry.get("mongodb.driver.pool.waitqueuesize").gauge().value(), 0);
            assertEquals(0, registry.get("mongodb.driver.pool.checkedout").gauge().value(), 0);
            assertEquals(2, registry.get("mongodb.driver.pool.checkout").timer().count());
            assertEquals(520, registry.get("mongodb.driver.pool.checkout").timer().totalTime(TimeUnit.MILLISECONDS), 0.001);
            assertEquals(1, registry.get("mongodb.driver.pool.checkoutfailed").counter().count(), 0);
            String scrape = registry.scrape();
            assertTrue(scrape.contains("mongodb_driver_pool_checkout_seconds_bucket"));
            assertTrue(scrape.contains("mongodb_driver_pool_checkoutfailed_total"));
            assertTrue(scrape.contains("server_address=\"mongo1:27017\""));
            listener.connectionPoolClosed(new ConnectionPoolClosedEvent(server));
            assertTrue(registry.getMeters().isEmpty());
        } finally {
            registry.close();
        }
    }
}
