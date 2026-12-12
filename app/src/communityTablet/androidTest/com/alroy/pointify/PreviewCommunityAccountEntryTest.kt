package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.AccountIdentity
import com.alroy.pointify.community.CommunityAccountController
import com.alroy.pointify.community.CommunityAccountGateway
import com.alroy.pointify.community.CommunityHostRoute
import com.alroy.pointify.community.R as CommunityR
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PreviewCommunityAccountEntryTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun guestsCanOpenAndDismissAccountBeforeGalleryLoads() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val registrations = AtomicInteger()
        val controller = CommunityAccountController(StubGateway(registrations)) {}
        try {
            compose.setContent {
                MaterialTheme {
                    CommunityHostRoute(
                        account = controller,
                        googleAvailable = true,
                        session = null,
                        onOpenGallery = {},
                        onExit = {},
                        preview = { _, _ -> Unit },
                        openFailed = true
                    )
                }
            }
            val label = context.getString(CommunityR.string.community_sign_in)
            compose.onNodeWithText(label).assertIsDisplayed().performClick()
            compose.onNodeWithText(context.getString(CommunityR.string.community_create_account))
                .performScrollTo().assertIsNotEnabled()
            compose.onNodeWithText(context.getString(CommunityR.string.community_email))
                .performScrollTo().performTextInput("test@example.invalid")
            compose.onNodeWithText(context.getString(CommunityR.string.community_password))
                .performScrollTo().performTextInput("fixture-password")
            compose.onNodeWithContentDescription(
                context.getString(CommunityR.string.community_show_password)
            ).performScrollTo().performClick()
            compose.onNodeWithContentDescription(
                context.getString(CommunityR.string.community_hide_password)
            ).assertIsDisplayed()
            val open = context.getString(CommunityR.string.community_create_account)
            compose.onNodeWithText(open).performScrollTo().assertIsEnabled()
            val close = context.getString(CommunityR.string.community_close)
            compose.onNodeWithContentDescription(close).performClick()
            compose.onNodeWithText(label).assertIsDisplayed()
            compose.onNodeWithText(open).assertDoesNotExist()
            assertEquals(0, registrations.get())
        } finally {
            compose.runOnIdle { controller.close() }
        }
    }

    private class StubGateway(private val registrations: AtomicInteger) : CommunityAccountGateway {
        override fun currentIdentity(): AccountIdentity? = null
        override suspend fun emailSignIn(email: String, password: String) = Unit
        override suspend fun createAccount(email: String, password: String) {
            registrations.incrementAndGet()
        }
        override suspend fun googleSignIn() = Unit
        override suspend fun sendVerification() = Unit
        override suspend fun refreshVerification() = Unit
        override suspend fun resetPassword(email: String) = Unit
        override suspend fun signOut() = false
    }
}
