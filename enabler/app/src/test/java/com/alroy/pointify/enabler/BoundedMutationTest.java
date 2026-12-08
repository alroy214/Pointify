package com.alroy.pointify.enabler;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class BoundedMutationTest {
    @Test public void timeoutIsUnknownAndNoSecondMutationIsQueued() throws Exception {
        BoundedMutation mutations = new BoundedMutation(100);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        try {
            assertEquals(BoundedMutation.Outcome.UNKNOWN, mutations.submit(() -> {
                calls.incrementAndGet();
                entered.countDown();
                release.await();
                return BoundedMutation.Outcome.ACCEPTED;
            }));
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            assertEquals(BoundedMutation.Outcome.BUSY, mutations.submit(() -> {
                calls.incrementAndGet();
                return BoundedMutation.Outcome.ACCEPTED;
            }));
            assertEquals(1, calls.get());
        } finally {
            release.countDown();
        }
    }

    @Test public void explicitResultsAndExceptionRemainDistinct() {
        BoundedMutation mutations = new BoundedMutation(1000);
        assertEquals(BoundedMutation.Outcome.ACCEPTED, mutations.submit(() -> BoundedMutation.Outcome.ACCEPTED));
        assertEquals(BoundedMutation.Outcome.REJECTED, mutations.submit(() -> BoundedMutation.Outcome.REJECTED));
        assertEquals(BoundedMutation.Outcome.UNKNOWN, mutations.submit(() -> { throw new IllegalStateException(); }));
    }

    @Test public void deadlinesRejectOldAndFarFutureCommands() {
        assertTrue(CommandDeadline.valid(100, 101));
        assertTrue(CommandDeadline.valid(100, 100 + CommandDeadline.MAX_MS));
        assertFalse(CommandDeadline.valid(100, 100));
        assertFalse(CommandDeadline.valid(100, 99));
        assertFalse(CommandDeadline.valid(100, 101 + CommandDeadline.MAX_MS));
        assertFalse(CommandDeadline.valid(100, Long.MAX_VALUE));
    }
}
