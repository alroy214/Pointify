package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityAccountPrivacyGateway
import com.alroy.pointify.community.CommunityAccountPrivacyState
import com.alroy.pointify.community.CommunityErasureConsent
import com.alroy.pointify.community.CommunityErasureState
import com.alroy.pointify.community.CommunityVisibilityReview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NativeSparkErasureGatewayTest {
    private val receipt = NativeSparkAcceptedErasure("a".repeat(64))

    @Test
    fun onlyFinalConsentRecordsAndFencesBeforeScheduling() = runBlocking {
        val recorded = mutableListOf<String>()
        val gateway = NativeSparkErasureGateway(noVisibility, Fixture(recorded)) {
            assertEquals(receipt.receipt, it)
            recorded += "scheduled"
        }
        val consent = requireNotNull(gateway.reauthenticateForDeletion())
        assertTrue(recorded.isEmpty())
        assertTrue(consent.requestDeletion())
        assertFalse(consent.requestDeletion())
        assertEquals(listOf("accepted", "fenced", "scheduled"), recorded)
        assertEquals(CommunityErasureState.Received, gateway.state.value.erasure)
    }

    @Test
    fun newGatewayRecoversTheAcceptedServerReceiptAfterEnqueueFailure() = runBlocking {
        val recorded = mutableListOf<String>()
        val fixture = Fixture(recorded)
        val first = NativeSparkErasureGateway(noVisibility, fixture) { error("fixture disk error") }
        assertTrue(requireNotNull(first.reauthenticateForDeletion()).requestDeletion())
        assertEquals(CommunityErasureState.Received, first.state.value.erasure)
        val next = NativeSparkErasureGateway(noVisibility, fixture) { recorded += "scheduled" }
        next.recoverAccepted()
        assertEquals(listOf("accepted", "fenced", "fenced", "scheduled"), recorded)
        assertEquals(CommunityErasureState.Received, next.state.value.erasure)
    }

    private inner class Fixture(val recorded: MutableList<String>) : NativeSparkErasureSession {
        var pending: NativeSparkAcceptedErasure? = null
        override suspend fun reauthenticate() = NativeSparkFreshConsent {
            recorded += "accepted"
            receipt.also { pending = it }
        }
        override suspend fun readCurrentPending() = pending
        override fun fenceOrdinaryUse() { recorded += "fenced" }
    }

    private val noVisibility = object : CommunityAccountPrivacyGateway {
        override val state = MutableStateFlow(CommunityAccountPrivacyState())
        override suspend fun setCommunityHidden(expected: CommunityVisibilityReview, hidden: Boolean) = false
        override suspend fun reauthenticateForDeletion(): CommunityErasureConsent? = null
    }
}
