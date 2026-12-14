package com.alroy.pointify

import android.os.Bundle
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.firebase.CommunityFirebaseBootstrap
import com.alroy.pointify.community.firebase.FirebaseEnvironment
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Manual protected Preview only. Never run against an account with real data. */
class LiveFirebasePreviewAcceptanceTest {
    @get:Rule
    val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun liveShapeProfileHideRestoreOnly() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("pointifyLiveVisibility") == "true")
        val target = runner.targetContext
        check(target.packageName == "com.alroy.pointify.preview")
        val config = checkNotNull(loadPreviewCommunityConfig(target))
        check(config.firebase.projectId == "pointify-community-preview")
        val pin = checkNotNull(args.getString("pointifyLiveVisibilityOwnerSha256"))
        check(pin.matches(Regex("[0-9a-f]{64}")))
        check(args.getString("pointifyDisposablePreviewOnly") == "true")
        check(args.getString("pointifyFirebaseProject") == "pointify-community-preview")
        val slot = checkNotNull(args.getString("pointifyLiveVisibilitySlot")?.toIntOrNull())
        check(slot in 1..10)
        val credential = readCredential(File(target.filesDir, "pointify-live-visibility.json"))
        val app = CommunityFirebaseBootstrap.initialize(
            target,
            FirebaseEnvironment.PREVIEW,
            config.firebase
        )
        val auth = FirebaseAuth.getInstance(app)
        check(auth.currentUser == null) { "A fresh disposable Android installation is required" }
        openAccount()
        awaitText("Email", "Guest account did not open the email form")
        // Do not include any semantics tree, screenshot, or raw instrumentation output in CI.
        ui.onNodeWithText("Email").performScrollTo().performTextInput(credential.getString("email"))
        ui.onNodeWithText("Password").performScrollTo().performTextInput(
            credential.getString("password")
        )
        ui.onNode(hasClickAction() and hasText("Sign in")).performScrollTo().performClick()
        await("Verified disposable Firebase user not observed") { matchesOwner(auth, pin) }
        reread()
        check(hasVisibleText("Hide profile and shapes")) { "Expected a visible disposable profile" }
        verifyLive(auth, pin, slot, hidden = false)
        try {
            change(auth, pin)
            await("Hide was not confirmed by Preview") { hidden() }
            // Reopen after Activity recreation so the observation cannot be an optimistic UI copy.
            reread()
            check(hidden()) { "Fresh Preview review did not observe Hide" }
            verifyLive(auth, pin, slot, hidden = true)
            runner.sendStatus(2, Bundle().apply { putString("pointifyVerifiedPhase", "Hide") })
        } finally {
            check(matchesOwner(auth, pin)) { "Owner changed; operator must check cleanup" }
            reread()
            if (hidden()) {
                change(auth, pin)
                await("Restore not confirmed") { hasVisibleText("Hide profile and shapes") }
            }
            reread()
            check(hasVisibleText("Hide profile and shapes")) { "Check Restore cleanup" }
            verifyLive(auth, pin, slot, hidden = false)
            runner.sendStatus(2, Bundle().apply { putString("pointifyVerifiedPhase", "Restore") })
        }
    }

    private fun readCredential(secret: File): JSONObject {
        return try {
            check(secret.length() in 1L..4096L)
            JSONObject(secret.readText()).also {
                check(it.keys().asSequence().toSet() == setOf("email", "password"))
            }
        } catch (_: Exception) {
            error("Protected disposable credentials unavailable")
        } finally {
            check(secret.delete()) { "Could not remove disposable credential envelope" }
        }
    }

    private fun verifyLive(auth: FirebaseAuth, pin: String, slot: Int, hidden: Boolean) {
        check(matchesOwner(auth, pin))
        val uid = checkNotNull(auth.currentUser).uid
        val db = FirebaseFirestore.getInstance(auth.app)
        val markerRef = db.collection("communityVectorOwnerVisibility").document(uid)
        val designRef = db.collection("designs").document("${uid}_$slot")
        val marker = Tasks.await(markerRef.get(Source.SERVER), 20, TimeUnit.SECONDS)
        val design = Tasks.await(designRef.get(Source.SERVER), 20, TimeUnit.SECONDS)
        check(matchesOwner(auth, pin))
        check(!marker.metadata.isFromCache && !design.metadata.isFromCache)
        check(marker.getString("state") == if (hidden) "hidden" else "visible")
        check(design.getString("ownerUid") == uid)
        check(design.getString("status") == if (hidden) "account_hidden" else "published")
    }

    private fun openAccount() {
        await("Account entry unavailable") { hasTag("nav-Account") }
        ui.onNodeWithTag("nav-Account").performClick()
    }

    private fun reread() {
        ui.activityRule.scenario.recreate()
        await("Account navigation unavailable after reopen") {
            hasTag("nav-Account") ||
                hasTag("account-privacy-check") ||
                hasTag("account-privacy-visibility")
        }
        if (!hasTag("account-privacy-check") && !hasTag("account-privacy-visibility")) openAccount()
        review()
    }

    private fun review() {
        await("Privacy pre-check unavailable") {
            hasTag("account-privacy-check") || hasTag("account-privacy-visibility")
        }
        if (hasTag("account-privacy-check")) {
            ui.onNodeWithTag("account-privacy-check").performScrollTo().performClick()
        }
        await("Preview privacy review unavailable; check rules and disposable account") {
            hasTag("account-privacy-visibility")
        }
    }

    private fun change(auth: FirebaseAuth, pin: String) {
        check(matchesOwner(auth, pin))
        ui.onNodeWithTag("account-privacy-visibility").performScrollTo().performClick()
        ui.onNodeWithTag("account-privacy-visibility-confirm").performClick()
    }

    private fun hidden() = hasVisibleText("Show profile and shapes")

    private fun hasVisibleText(text: String) =
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun hasTag(tag: String) = ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun awaitText(text: String, problem: String) = await(problem) { hasVisibleText(text) }

    private fun await(problem: String, predicate: () -> Boolean) {
        try {
            ui.waitUntil(timeoutMillis = 30_000, condition = predicate)
        } catch (_: Exception) {
            error(problem)
        }
    }

    private fun matchesOwner(auth: FirebaseAuth, pin: String): Boolean {
        val user = auth.currentUser ?: return false
        val digest = MessageDigest.getInstance("SHA-256")
        val actual = digest.digest(user.uid.toByteArray(Charsets.UTF_8)).joinToString("") {
            (it.toInt() and 255).toString(16).padStart(2, '0')
        }
        return user.isEmailVerified &&
            auth.app.options.projectId == "pointify-community-preview" && actual == pin
    }
}
