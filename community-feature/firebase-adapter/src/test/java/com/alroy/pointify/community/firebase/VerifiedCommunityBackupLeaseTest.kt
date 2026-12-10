package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.AccountIdentity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifiedCommunityBackupLeaseTest {
    private val lease = VerifiedCommunityBackupLease()
    private val alice = AccountIdentity("alice", true)
    private val bob = AccountIdentity("bob", true)

    @Test fun unverifiedAccountCannotReceiveLeaseAndVerificationIssuesItOnce() {
        lease.reconcile(alice.copy(verified = false))
        assertNull(lease.identity.value)
        lease.reconcile(alice)
        val issued = checkNotNull(lease.identity.value)
        lease.reconcile(alice.copy())
        assertSame(issued, lease.identity.value)
        assertTrue(lease.isCurrent(issued, alice))
    }

    @Test fun directAuthChangeRejectsStaleLeaseBeforeListenerRuns() {
        lease.reconcile(alice)
        val issued = checkNotNull(lease.identity.value)
        assertFalse(lease.isCurrent(issued, null))
        assertFalse(lease.isCurrent(issued, bob))
        assertFalse(lease.isCurrent(issued, alice.copy(verified = false)))
    }

    @Test fun switchingAndReauthenticationDontReusePriorReviewLease() {
        lease.reconcile(alice)
        val first = checkNotNull(lease.identity.value)
        lease.reconcile(bob)
        val second = checkNotNull(lease.identity.value)
        assertFalse(lease.isCurrent(first, alice))
        assertTrue(lease.isCurrent(second, bob))
        lease.reconcile(null)
        assertFalse(lease.isCurrent(second, bob))
        lease.reconcile(alice)
        assertNotSame(first, lease.identity.value)
        assertFalse(lease.isCurrent(first, alice))
    }
}
