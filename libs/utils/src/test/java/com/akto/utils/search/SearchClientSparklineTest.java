package com.akto.utils.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class SearchClientSparklineTest {
    @Test
    void firstAndLastSessionsFitInTwelveAlignedBuckets() {
        long start = 1797584770769L;
        for (long end : new long[] {1798112011257L, start + TimeUnit.DAYS.toMillis(84),
                                    start + TimeUnit.DAYS.toMillis(365)}) {
            long interval = SearchClient.sparklineIntervalMs(start, end);
            assertTrue(end / interval - start / interval < 12, "First bucket dropped for end " + end);
        }
    }

    @Test
    void shortRangesKeepTheHourlyMinimum() {
        assertEquals(TimeUnit.HOURS.toMillis(1), SearchClient.sparklineIntervalMs(0, 1));
    }
}
