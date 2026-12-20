package com.akto.usage;

import com.akto.dto.usage.MetricTypes;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;

public class ScheduledUsageTest {
    @Test
    public void consolidatesOnlyAfterAllMetrics() {
        List<MetricTypes> recorded = new ArrayList<>();
        AtomicInteger updates = new AtomicInteger();
        UsageMetricHandler.recordScheduledMetrics(MetricTypes.measured(), recorded::add, 42, () -> {
            assertEquals(MetricTypes.measured(), recorded);
            updates.incrementAndGet();
        });
        assertEquals(1, updates.get());
    }

    @Test
    public void partialFailureDoesNotBlockRemainingMetricsOrConsolidation() {
        List<MetricTypes> recorded = new ArrayList<>();
        AtomicInteger updates = new AtomicInteger();
        UsageMetricHandler.recordScheduledMetrics(MetricTypes.measured(), type -> {
            if (type == MetricTypes.ACTIVE_ENDPOINTS) throw new IllegalStateException("missing measurement");
            recorded.add(type);
        }, 42, updates::incrementAndGet);
        List<MetricTypes> expected = new ArrayList<>(MetricTypes.measured());
        expected.remove(MetricTypes.ACTIVE_ENDPOINTS);
        assertEquals(expected, recorded);
        assertEquals(1, updates.get());
    }

    @Test
    public void noSuccessfulMetricLeavesOrganizationUntouched() {
        AtomicInteger updates = new AtomicInteger();
        UsageMetricHandler.recordScheduledMetrics(Collections.singletonList(MetricTypes.ACTIVE_ENDPOINTS),
                type -> { throw new IllegalStateException("missing measurement"); }, 42, updates::incrementAndGet);
        assertEquals(0, updates.get());
    }
}
