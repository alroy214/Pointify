package com.alroy.pointify

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.CommunityDesignPayload
import com.alroy.pointify.community.DownloadedDesign
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.StudioStore
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val PNG_QUALITY = 100

@RunWith(AndroidJUnit4::class)
class NativeCommunityBridgeDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = StudioStore(context)
    private val images = LocalImages(context)

    @Test
    fun reviewedVectorDoesNotChangeStudio() = runBlocking {
        withDesign { profile ->
            var preview: NativeCommunityPreview? = null
            val bridge = NativeCommunityStudioBridge(store, images) { preview = it }
            val source = bridge.listSources().single { it.title == profile.name }
            val before = store.states.first()
            val payload = bridge.resolveReviewedSource(source.id)
            bridge.openValidatedPreview(
                DownloadedDesign("remote", profile.name, "fixture", payload)
            )
            assertEquals(profile.design, requireNotNull(preview).design)
            assertNull(requireNotNull(preview).imageCopy())
            assertEquals(before, store.states.first())
        }
    }

    @Test
    fun editedOrDeletedSourceRequiresNewReview() = runBlocking {
        withDesign { profile ->
            val bridge = NativeCommunityStudioBridge(store, images) {}
            val source = bridge.listSources().single { it.title == profile.name }
            store.change { state ->
                state.copy(saved = listOf(profile.copy(name = "Changed fixture")))
            }
            assertTrue(runCatching { bridge.resolveReviewedSource(source.id) }.isFailure)
            store.change { it.copy(saved = emptyList()) }
            assertTrue(runCatching { bridge.resolveReviewedSource(source.id) }.isFailure)
        }
    }

    @Test
    fun importedImageRoundTripsWithoutCreatingAnotherFile() = runBlocking {
        val imageId = images.importBytes(png(Color.BLUE))
        try {
            withDesign(PointerDesign(imageId = imageId)) { profile ->
                var preview: NativeCommunityPreview? = null
                val bridge = NativeCommunityStudioBridge(store, images) { preview = it }
                val source = bridge.listSources().single { it.title == profile.name }
                val before = store.states.first()
                val beforeFiles = imageFiles()
                val payload = bridge.resolveReviewedSource(source.id)
                assertArrayEquals(images.exportBytes(imageId), payload.imageCopy())
                bridge.openValidatedPreview(
                    DownloadedDesign("remote", profile.name, "fixture", payload)
                )
                val candidate = requireNotNull(preview)
                assertNotNull(candidate.imageCopy())
                assertNull(candidate.design.imageId)
                assertEquals(before, store.states.first())
                assertEquals(beforeFiles, imageFiles())
            }
        } finally {
            images.remove(imageId)
        }
    }

    @Test
    fun malformedOrInvisibleImageNeverReachesPreview() = runBlocking {
        var called = false
        val bridge = NativeCommunityStudioBridge(store, images) { called = true }
        val before = store.states.first()
        val beforeFiles = imageFiles()
        val pointer = PointerDesign().toCommunityPointer()
        listOf("not a PNG".toByteArray(), png(Color.TRANSPARENT)).forEach { bytes ->
            val design = DownloadedDesign(
                "remote",
                "Fixture",
                "fixture",
                CommunityDesignPayload(pointer, bytes)
            )
            assertTrue(runCatching { bridge.openValidatedPreview(design) }.isFailure)
        }
        assertFalse(called)
        assertEquals(before, store.states.first())
        assertEquals(beforeFiles, imageFiles())
    }

    private suspend fun withDesign(
        design: PointerDesign = PointerDesign(),
        block: suspend (SavedPointer) -> Unit
    ) {
        val before: StudioState = store.states.first()
        val profile = SavedPointer(UUID.randomUUID().toString(), "Bridge fixture", design)
        try {
            store.change { it.copy(saved = listOf(profile)) }
            block(profile)
        } finally {
            store.change { before }
        }
    }

    private fun imageFiles(): Set<String> =
        context.filesDir.resolve("pointers").list()?.toSet().orEmpty()

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            return ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it))
                it.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
