package com.alroy.pointify

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsPermissionResumeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun returningToSettingsRefreshesExternalPermissionGrantsAndRevocations() {
        val owner = TestOwner()
        var permission = false
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                val granted by rememberPermissionOnResume { permission }
                Text(if (granted) "Granted" else "Permission needed")
            }
        }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithText("Permission needed").assertIsDisplayed()

        changePermissionInSystemSettings(owner) { permission = true }
        compose.onNodeWithText("Granted").assertIsDisplayed()

        changePermissionInSystemSettings(owner) { permission = false }
        compose.onNodeWithText("Permission needed").assertIsDisplayed()
    }

    private fun changePermissionInSystemSettings(owner: TestOwner, change: () -> Unit) {
        compose.runOnIdle {
            owner.registry.currentState = Lifecycle.State.CREATED
            change()
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
    }

    private class TestOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }
}
