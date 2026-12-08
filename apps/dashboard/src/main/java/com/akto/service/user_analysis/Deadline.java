package com.akto.service.user_analysis;

import java.util.function.LongSupplier;

/** A wall-clock budget shared by the cron's summary stages, so one account cannot hold up the rest. */
public final class Deadline {
    private final long endMs;
    private final LongSupplier clock;

    private Deadline(long endMs, LongSupplier clock) {
        this.endMs = endMs;
        this.clock = clock;
    }

    public static Deadline afterMs(long budgetMs) {
        return afterMs(budgetMs, System::currentTimeMillis);
    }

    public static Deadline afterMs(long budgetMs, LongSupplier clock) {
        return new Deadline(clock.getAsLong() + budgetMs, clock);
    }

    public boolean expired() {
        return clock.getAsLong() >= endMs;
    }
}
