package com.alroy.pointify.enabler;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class BridgeLeaseTest {
    @Test public void startsUnavailableAndExpiresAtDeadline() {
        BridgeLease lease = new BridgeLease();
        assertEquals(0, lease.token(0));
        lease.renew(100);
        long token = lease.token(100);
        assertNotEquals(0, token);
        assertEquals(token, lease.token(100 + BridgeLease.LEASE_MS - 1));
        assertEquals(0, lease.token(100 + BridgeLease.LEASE_MS));
    }

    @Test public void healthyRenewalPreservesGenerationAndExtendsValidity() {
        BridgeLease lease = new BridgeLease();
        lease.renew(100);
        long token = lease.token(100);
        lease.renew(60_100);
        assertEquals(token, lease.token(90_100));
        assertEquals(150_100, lease.deadline());
    }

    @Test public void reconnectCannotRevalidateOldCommands() {
        BridgeLease lease = new BridgeLease();
        lease.renew(100);
        long old = lease.token(100);
        assertTrue(lease.lose());
        assertFalse(lease.lose());
        assertEquals(0, lease.token(101));
        lease.renew(102);
        assertNotEquals(old, lease.token(102));
    }

    @Test public void lateRenewalAfterStallCreatesNewGeneration() {
        BridgeLease lease = new BridgeLease();
        lease.renew(100);
        long old = lease.token(100);
        lease.renew(100 + BridgeLease.LEASE_MS);
        assertNotEquals(old, lease.token(100 + BridgeLease.LEASE_MS));
    }
}
