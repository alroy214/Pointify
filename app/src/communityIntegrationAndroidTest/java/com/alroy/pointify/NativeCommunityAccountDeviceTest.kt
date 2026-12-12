package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.alroy.pointify.community.AccountIdentity
import com.alroy.pointify.community.CommunityAccountController
import com.alroy.pointify.community.CommunityAccountGateway
import com.alroy.pointify.community.CommunityHostRoute
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val SIGN_OUT_TIMEOUT_MS = 10_000L

@RunWith(AndroidJUnit4::class)
class NativeCommunityAccountDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun verifiedAccountOpensOnceAndCanSignOut() {
        val failed = mutableStateOf(false)
        var opens = 0
        compose.setContent {
            val account = remember { CommunityAccountController(FakeGateway()) {} }
            MaterialTheme {
                CommunityHostRoute(
                    account = account,
                    googleAvailable = true,
                    session = null,
                    onOpenGallery = {
                        opens++
                        failed.value = true
                    },
                    onExit = {},
                    preview = { _, _ -> },
                    openFailed = failed.value
                )
            }
        }
        compose.onNodeWithText("Could not load designs").assertIsDisplayed()
        compose.onNodeWithText("Open community gallery").assertDoesNotExist()
        compose.onNodeWithText("Continue with Google").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, opens) }
        compose.onNodeWithText("My profile").performClick()
        compose.onNodeWithText("Sign out").performScrollTo().assertIsDisplayed().performClick()
        compose.waitUntil(SIGN_OUT_TIMEOUT_MS) {
            compose.onAllNodesWithText("Continue with Google").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Continue with Google").assertIsDisplayed()
        compose.onNodeWithText("Email").assertIsDisplayed()
        compose.onNodeWithText("Password").assertIsDisplayed()
        compose.onNodeWithText("Forgot password?").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Create account").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Show password").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Hide password").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Show password").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Email").assertDoesNotExist()
        compose.onNodeWithText("Sign in").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Show password").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, opens) }
    }

    @Test
    fun signedInUnverifiedAccountOpensCatalogAndGetsVerificationActionsOnly() {
        val failed = mutableStateOf(false)
        var opens = 0
        compose.setContent {
            val account = remember { CommunityAccountController(FakeGateway(verified = false)) {} }
            MaterialTheme {
                CommunityHostRoute(
                    account = account,
                    googleAvailable = true,
                    session = null,
                    onOpenGallery = {
                        opens++
                        failed.value = true
                    },
                    onExit = {},
                    preview = { _, _ -> },
                    openFailed = failed.value
                )
            }
        }
        compose.onNodeWithText("My profile").performClick()
        compose.onNodeWithText("Send verification email").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Continue with Google").assertDoesNotExist()
        compose.onNodeWithText("Sign in", substring = true).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, opens) }
    }

    private class FakeGateway(verified: Boolean = true) : CommunityAccountGateway {
        private var identity: AccountIdentity? = AccountIdentity("fixture", verified)

        override fun currentIdentity() = identity

        override suspend fun emailSignIn(email: String, password: String) = Unit

        override suspend fun googleSignIn() = Unit

        override suspend fun sendVerification() = Unit

        override suspend fun refreshVerification() = Unit

        override suspend fun resetPassword(email: String) = Unit

        override suspend fun signOut(): Boolean {
            identity = null
            return true
        }
    }
}
