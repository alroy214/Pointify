package com.alroy.pointify.enabler;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class BoundedStatusTest {
    @Test public void blockedProbeFailsClosedWithoutQueueingAnother() throws Exception {
        BoundedStatus status = new BoundedStatus(100);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        try {
            assertFalse(status.query(() -> {
                calls.incrementAndGet();
                entered.countDown();
                release.await();
                return true;
            }));
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            assertFalse(status.query(() -> {
                calls.incrementAndGet();
                return true;
            }));
            assertEquals(1, calls.get());
        } finally {
            release.countDown();
        }
    }

    @Test public void successfulAndFailedProbesReturnTruthfulStatus() {
        BoundedStatus status = new BoundedStatus(1000);
        assertTrue(status.query(() -> true));
        assertFalse(status.query(() -> false));
        assertFalse(status.query(() -> { throw new IllegalStateException("test"); }));
    }
}
