package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.alroy.pointify.community.AccountIdentity
import com.alroy.pointify.community.CommunityAccountController
import com.alroy.pointify.community.CommunityAccountDestination
import com.alroy.pointify.community.CommunityAccountGateway
import com.alroy.pointify.community.CommunityAccountPrivacyGateway
import com.alroy.pointify.community.CommunityAccountPrivacyState
import com.alroy.pointify.community.CommunityErasureConsent
import com.alroy.pointify.community.CommunityErasureState
import com.alroy.pointify.community.CommunityVisibilityReview
import com.alroy.pointify.community.PreviewAccountVisibilityGateway
import com.alroy.pointify.community.VerifiedPreviewVisibilityTransport
import com.alroy.pointify.community.VisibilityWireRequest
import com.alroy.pointify.community.VisibilityWireResponse
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PreviewCommunityPrivacyConsentTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun existingAccountDestinationHasNoPrivacyActionsWithoutProvider() = withPage(null) {
        node("account-privacy-visibility").assertDoesNotExist()
        node("account-privacy-delete").assertDoesNotExist()
        node("account-privacy-pending").assertDoesNotExist()
    }

    @Test
    fun visibilityRequiresExplicitConsentAndUsesCurrentRevision() {
        val fixture = PrivacyFixture()
        withPage(fixture) {
            node("account-privacy-visibility").performScrollTo().performClick()
            assertEquals(0, fixture.visibilityWrites.get())
            node("account-privacy-cancel").performClick()
            assertEquals(0, fixture.visibilityWrites.get())
            node("account-privacy-visibility").performScrollTo().performClick()
            compose.runOnIdle { fixture.replaceRevision() }
            node("account-privacy-visibility-confirm").assertIsNotEnabled()
            node("account-privacy-cancel").performClick()
            node("account-privacy-visibility").performScrollTo().performClick()
            node("account-privacy-visibility-confirm").performClick()
            compose.waitUntil(5_000) { fixture.visibilityWrites.get() == 1 }
            assertTrue(fixture.state.value.visibility?.hidden == true)
            node("account-privacy-visibility").performScrollTo().performClick()
            node("account-privacy-visibility-confirm").performClick()
            compose.waitUntil(5_000) { fixture.visibilityWrites.get() == 2 }
            assertFalse(checkNotNull(fixture.state.value.visibility).hidden)
            assertEquals(0, fixture.deleteRequests.get())
        }
    }

    @Test
    fun reauthAloneCannotDeleteFinalConsentRequestsOnceAndShowsPending() {
        val fixture = PrivacyFixture()
        withPage(fixture) {
            node("account-privacy-delete").performScrollTo().performClick()
            node("account-privacy-cancel").performClick()
            assertEquals(0, fixture.reauthAttempts.get())
            assertEquals(0, fixture.deleteRequests.get())
            node("account-privacy-delete").performScrollTo().performClick()
            node("account-privacy-reauth").performClick()
            node("account-privacy-delete-confirm").assertIsDisplayed()
            assertEquals(1, fixture.reauthAttempts.get())
            assertEquals(0, fixture.deleteRequests.get())
            node("account-privacy-cancel").performClick()
            assertEquals(0, fixture.deleteRequests.get())
            node("account-privacy-delete").performScrollTo().performClick()
            node("account-privacy-reauth").performClick()
            node("account-privacy-delete-confirm").performClick()
            compose.waitUntil(5_000) { fixture.deleteRequests.get() == 1 }
            node("account-privacy-pending").performScrollTo().assertIsDisplayed()
            node("account-privacy-delete").assertDoesNotExist()
            assertEquals(2, fixture.reauthAttempts.get())
            assertEquals(1, fixture.deleteRequests.get())
            assertEquals(0, fixture.visibilityWrites.get())
        }
    }

    @Test
    fun explicitCheckHideAndRestoreUseTheRealPreviewGatewayWithoutDeletion() {
        val fixture = ReviewedVisibilityTransport()
        val gateway = PreviewAccountVisibilityGateway(fixture)
        withPage(gateway) {
            node("account-privacy-visibility").assertDoesNotExist()
            node("account-privacy-delete").assertDoesNotExist()
            assertEquals(emptyList<VisibilityWireRequest>(), fixture.requests)
            node("account-privacy-check").performScrollTo().performClick()
            compose.waitUntil(5_000) { gateway.state.value.visibility?.revision == "4" }
            node("account-privacy-visibility").performScrollTo().performClick()
            node("account-privacy-cancel").performClick()
            assertEquals(listOf("GET"), fixture.requests.map { it.method })
            node("account-privacy-visibility").performScrollTo().performClick()
            node("account-privacy-visibility-confirm").performClick()
            compose.waitUntil(5_000) { gateway.state.value.visibility?.hidden == true }
            node("account-privacy-visibility").performScrollTo().performClick()
            node("account-privacy-visibility-confirm").performClick()
            compose.waitUntil(5_000) { gateway.state.value.visibility?.revision == "6" }
            assertFalse(checkNotNull(gateway.state.value.visibility).hidden)
            assertEquals(listOf("GET", "POST", "POST"), fixture.requests.map { it.method })
            assertEquals(
                listOf(
                    null,
                    """{"hidden":true,"expectedRevision":"4"}""",
                    """{"hidden":false,"expectedRevision":"5"}"""
                ),
                fixture.requests.map { it.body }
            )
            assertTrue(fixture.requests.all { it.path == "/v2/community/account/visibility" })
            node("account-privacy-delete").assertDoesNotExist()
        }
    }

    private class ReviewedVisibilityTransport : VerifiedPreviewVisibilityTransport {
        val requests = java.util.concurrent.CopyOnWriteArrayList<VisibilityWireRequest>()

        override fun isCurrentVerifiedPreviewSession() = true

        override suspend fun exchange(request: VisibilityWireRequest): VisibilityWireResponse {
            requests += request
            val body = when (requests.size) {
                1 -> """{"hidden":false,"revision":"4"}"""
                2 -> """{"hidden":true,"revision":"5"}"""
                3 -> """{"hidden":false,"revision":"6"}"""
                else -> error("Unexpected visibility request")
            }
            return VisibilityWireResponse(200, "application/json", body)
        }
    }

    private fun node(tag: String) = compose.onNodeWithTag(tag)

    private fun withPage(privacy: CommunityAccountPrivacyGateway?, assertions: () -> Unit) {
        val account = CommunityAccountController(VerifiedFixture()) {}
        try {
            compose.setContent {
                MaterialTheme {
                    CommunityAccountDestination(
                        account,
                        false,
                        session = null,
                        preview = { _, _ -> },
                        close = {},
                        settingsLabel = "Settings",
                        onSettings = {},
                        privacy = privacy,
                        expandableDesigns = true
                    )
                }
            }
            assertions()
        } finally {
            compose.runOnIdle { account.close() }
        }
    }

    private class PrivacyFixture : CommunityAccountPrivacyGateway {
        override val state = MutableStateFlow(
            CommunityAccountPrivacyState(
                CommunityVisibilityReview(hidden = false, revision = "visibility:0"),
                CommunityErasureState.Ready
            )
        )
        val visibilityWrites = AtomicInteger()
        val reauthAttempts = AtomicInteger()
        val deleteRequests = AtomicInteger()

        fun replaceRevision() {
            val prior = checkNotNull(state.value.visibility)
            state.value = state.value.copy(visibility = prior.copy(revision = "visibility:reread"))
        }

        override suspend fun setCommunityHidden(
            expected: CommunityVisibilityReview,
            hidden: Boolean
        ): Boolean {
            if (state.value.visibility != expected) return false
            val next = visibilityWrites.get() + 1
            state.value = state.value.copy(
                visibility = CommunityVisibilityReview(hidden, "visibility:$next")
            )
            visibilityWrites.incrementAndGet()
            return true
        }

        override suspend fun reauthenticateForDeletion(): CommunityErasureConsent {
            reauthAttempts.incrementAndGet()
            return CommunityErasureConsent {
                state.value = state.value.copy(erasure = CommunityErasureState.Received)
                deleteRequests.incrementAndGet()
                true
            }
        }
    }

    private class VerifiedFixture : CommunityAccountGateway {
        override fun currentIdentity() = AccountIdentity("local-privacy-fixture", true)
        override suspend fun emailSignIn(email: String, password: String) = Unit
        override suspend fun googleSignIn() = Unit
        override suspend fun sendVerification() = Unit
        override suspend fun refreshVerification() = Unit
        override suspend fun resetPassword(email: String) = Unit
        override suspend fun signOut() = false
    }
}
