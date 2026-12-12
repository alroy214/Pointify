package com.alroy.pointify

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.StudioStore
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ImportedGifTrialTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun importedGifStartsOnlyOnceAfterExplicitConfirmation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val gif = File.createTempFile("trial-cursor", ".gif", context.cacheDir)
        try {
            gif.writeText("GIF89a")
            val registryOwner = GifPickerFixture(Uri.fromFile(gif))
            val started = AtomicInteger()
            val trial: suspend (ByteArray) -> Boolean = { bytes ->
                assertEquals("GIF89a", bytes.decodeToString())
                started.incrementAndGet()
                true
            }
            compose.setContent {
                val files = remember {
                    StudioFileOperations(context, StudioStore(context), LocalImages(context))
                }
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides registryOwner,
                    LocalImportedGifTrial provides trial
                ) {
                    MaterialTheme {
                        val actions = rememberStudioFileActions(
                            files, emptyList(), true, { true }, {}, {},
                            { error("GIF must not become a static draft") },
                            { error("GIF must not create a saved design") },
                            {}
                        )
                        Button(onClick = actions.importDesign) { Text("Open fixture file") }
                    }
                }
            }
            fun openTrial() {
                compose.onNodeWithText("Open fixture file").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText("Try GIF as cursor?").fetchSemanticsNodes().size == 1
                }
                assertEquals(0, started.get())
            }
            openTrial()
            compose.onNodeWithText(context.getString(android.R.string.cancel))
                .assertIsDisplayed().performClick()
            assertEquals(0, started.get())

            openTrial()
            compose.onNodeWithText("Try GIF").assertIsDisplayed().performClick()
            compose.waitUntil(10_000) { started.get() == 1 }
            compose.onNodeWithText("Try GIF as cursor?").assertDoesNotExist()
            assertEquals(1, started.get())
        } finally {
            gif.delete()
        }
    }
}

private class GifPickerFixture(private val uri: Uri) : ActivityResultRegistryOwner {
    override val activityResultRegistry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?
        ) {
            dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
        }
    }
}
