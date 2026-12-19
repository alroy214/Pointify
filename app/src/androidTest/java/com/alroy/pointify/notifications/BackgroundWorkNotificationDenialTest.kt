package com.alroy.pointify.notifications

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.BackgroundWorkNotificationHost
import com.alroy.pointify.BackgroundWorkNotificationSetting
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

@SdkSuppress(minSdkVersion = 33)
class BackgroundWorkNotificationDenialTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun androidDenialDoesNotBlockWorkOrPromptAgain() {
        val prefsKey = "work-notice-denial-${UUID.randomUUID()}"
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val denied = DenyingPermissionRegistry()
        var operations = 0
        try {
            compose.setContent {
                val wrapped = rememberDeniedContext(prefsKey)
                CompositionLocalProvider(
                    LocalContext provides wrapped,
                    LocalActivityResultRegistryOwner provides denied
                ) {
                    BackgroundWorkNotificationHost {
                        Column {
                            BackgroundWorkNotificationSetting(settingsCard = true)
                            Button(
                                onClick = {
                                    operations++
                                    for (kind in BackgroundWorkKind.entries) {
                                        BackgroundWorkNotifications.offer(wrapped, kind)
                                    }
                                },
                                modifier = Modifier.testTag("work-after-permission-denial")
                            ) { Text("Start work") }
                        }
                    }
                }
            }
            val preference = compose.onNode(
                hasTestTag("background-work-notifications") and
                    hasAnyAncestor(hasTestTag("settings-notifications-card"))
            )
            preference.performClick().assertIsOn()
            val work = compose.onNodeWithTag("work-after-permission-denial")
            work.assertIsEnabled().performClick()
            preference.performClick()
            preference.performClick().assertIsOn()
            work.assertIsEnabled().performClick()
            compose.runOnIdle {
                assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), denied.launches)
                assertEquals(2, operations)
                assertNull(BackgroundWorkNotifications.offerState.value)
            }
        } finally {
            BackgroundWorkKind.entries.forEach(BackgroundWorkNotifications::dismissOffer)
            base.deleteSharedPreferences(prefsKey)
        }
    }

    private class DenyingPermissionRegistry : ActivityResultRegistryOwner {
        val launches = mutableListOf<Any?>()
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ) {
                launches.add(input)
                dispatchResult(requestCode, false)
            }
        }
    }
}

@Composable
private fun rememberDeniedContext(prefsKey: String): Context {
    val context = LocalContext.current
    return remember(context, prefsKey) {
        object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this

            override fun getSharedPreferences(name: String, mode: Int) =
                context.getSharedPreferences(prefsKey, mode)

            override fun checkSelfPermission(permission: String): Int = if (
                permission == Manifest.permission.POST_NOTIFICATIONS
            ) {
                PackageManager.PERMISSION_DENIED
            } else {
                super.checkSelfPermission(permission)
            }
        }
    }
}
