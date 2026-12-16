package com.alroy.pointify.community.firebase

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class NativePreviewVisibilitySessionTest {
    private class Identity(val uid: String)

    @Test
    fun defaultOffNeverReadsTheAccountOrToken() = runBlocking {
        val session = NativePreviewVisibilitySession<Identity>(
            currentVerifiedPreviewUser = { error("must not read a disabled account") },
            readIdToken = { error("must not issue a disabled token") }
        )
        assertNull(session.currentBinding())
    }

    @Test
    fun replacingAnIdenticalUidDoesNotInheritThePriorGeneration() = runBlocking {
        var user = Identity("same-uid")
        var calls = 0
        val session = NativePreviewVisibilitySession(
            enabled = true,
            currentVerifiedPreviewUser = { user },
            readIdToken = { calls++; "fixture-bearer" }
        )
        val old = requireNotNull(session.currentBinding())
        assertSame(old, session.currentBinding())
        assertEquals("fixture-bearer", old.getFirebaseIdToken())
        user = Identity(user.uid)
        val replacement = requireNotNull(session.currentBinding())
        assertNotSame(old, replacement)
        assertNull(old.getFirebaseIdToken())
        assertEquals(1, calls)
    }

    @Test
    fun changeDuringTokenAwaitDropsItAndCloseDoesNotReopenTheHost() = runBlocking {
        val user = Identity("owner")
        lateinit var session: NativePreviewVisibilitySession<Identity>
        session = NativePreviewVisibilitySession(
            enabled = true,
            currentVerifiedPreviewUser = { user },
            readIdToken = {
                session.invalidate()
                "discarded-bearer"
            }
        )
        val stale = requireNotNull(session.currentBinding())
        assertNull(stale.getFirebaseIdToken())
        assertNotSame(stale, session.currentBinding())
        session.close()
        assertNull(session.currentBinding())
    }

    @Test
    fun transitionRevokesEvenWhenTheSdkReturnsTheSameObject() = runBlocking {
        val sameUserObject = Identity("same-uid")
        var user: Identity? = sameUserObject
        val session = NativePreviewVisibilitySession(
            enabled = true,
            currentVerifiedPreviewUser = { user },
            readIdToken = { "fixture-bearer" }
        )
        val stale = requireNotNull(session.currentBinding())
        user = null
        assertNull(session.currentBinding())
        user = sameUserObject
        val active = requireNotNull(session.currentBinding())
        assertNotSame(stale, active)
        assertNull(stale.getFirebaseIdToken())
        assertEquals("fixture-bearer", active.getFirebaseIdToken())
    }

    @Test
    fun failedAuthObservationDeniesOldGenerationEvenIfOwnerReturns() = runBlocking {
        val user = Identity("owner")
        var sourceUnavailable = false
        val session = NativePreviewVisibilitySession(
            enabled = true,
            currentVerifiedPreviewUser = { check(!sourceUnavailable); user },
            readIdToken = { "fixture-bearer" }
        )
        val stale = requireNotNull(session.currentBinding())
        sourceUnavailable = true
        assertNull(stale.getFirebaseIdToken())
        sourceUnavailable = false
        assertNotSame(stale, session.currentBinding())
        assertNull(stale.getFirebaseIdToken())
    }
}
