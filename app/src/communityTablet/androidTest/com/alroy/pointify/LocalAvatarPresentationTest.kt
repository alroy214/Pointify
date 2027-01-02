package com.alroy.pointify

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.CommunityCategory
import com.alroy.pointify.community.CommunityDesignPayload
import com.alroy.pointify.community.CommunityExpertMedia
import com.alroy.pointify.community.CommunityPointer
import com.alroy.pointify.community.CommunityProfileController
import com.alroy.pointify.community.CommunityProfileRepository
import com.alroy.pointify.community.CommunityStudioBridge
import com.alroy.pointify.community.DownloadedDesign
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.community.LocalExpertAvatarStore
import com.alroy.pointify.community.LocalPublicationSource
import com.alroy.pointify.community.ProfileDraft
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class LocalAvatarPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun vectorStillRendersAtCenterOfBottomAvatarSizedSlot() {
        val design =
            GalleryDesign("local-test", "owner", "", "Dot", "", CommunityCategory.CLASSIC, 0, dot)
        compose.setContent {
            MaterialTheme {
                CommunityCatalogPreview(
                    design,
                    Modifier.size(26.dp).background(Color.White).testTag("nav-avatar-fixture")
                )
            }
        }
        val pixels = compose.onNodeWithTag("nav-avatar-fixture").captureToImage().toPixelMap()
        assertEquals(Color.Magenta, pixels[pixels.width / 2, pixels.height / 2])
    }

    @Test
    fun avatarChooserOmitsImagesAndRejectsRasterResultsWhileKeepingVectors() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = LocalExpertAvatarStore(context, UUID.randomUUID().toString())
        val remoteWrites = AtomicInteger()
        val resolves = AtomicInteger()
        val profile = ProfileDraft("cosmic_fox_1234", "cosmic_fox_1234")
        val media = png()
        val expert = LocalPublicationSource("expert:fixture", "Test expert", media)
        val stale = LocalPublicationSource("stale-vector", "Stale vector")
        val vector = LocalPublicationSource("vector", "Vector")
        val repository = object : CommunityProfileRepository {
            override suspend fun loadMyProfile() = profile
            override suspend fun saveMyProfile(profile: ProfileDraft): ProfileDraft {
                remoteWrites.incrementAndGet()
                return profile
            }
        }
        val studio = object : CommunityStudioBridge {
            override suspend fun listSources() = listOf(expert, stale, vector)
            override suspend fun resolveReviewedSource(sourceId: String): CommunityDesignPayload {
                resolves.incrementAndGet()
                return CommunityDesignPayload(dot, null, media.takeIf { sourceId != vector.id })
            }

            override suspend fun openValidatedPreview(design: DownloadedDesign) = Unit
        }
        val controller = CommunityProfileController(repository, studio, storage)
        try {
            compose.setContent {}
            compose.runOnIdle { controller.load() }
            compose.waitUntil(5_000) {
                controller.state.value.loaded && !controller.state.value.busy
            }
            compose.runOnIdle {
                controller.beginEdit()
                controller.choosePointer()
            }
            compose.waitUntil(5_000) {
                controller.state.value.sources != null && !controller.state.value.busy
            }
            assertEquals(listOf(stale, vector), controller.state.value.sources)
            compose.runOnIdle { controller.pickPointer(expert.id) }
            assertEquals(0, resolves.get())
            compose.runOnIdle { controller.pickPointer(stale.id) }
            compose.waitUntil(5_000) {
                controller.state.value.failed && !controller.state.value.busy
            }
            assertEquals(profile, controller.state.value.draft)
            assertNull(controller.state.value.localAvatar)
            assertEquals(0, remoteWrites.get())
            compose.runOnIdle { controller.pickPointer(vector.id) }
            compose.waitUntil(5_000) {
                controller.state.value.draft.avatar.pointer == dot && !controller.state.value.busy
            }
            compose.runOnIdle { controller.save() }
            compose.waitUntil(5_000) {
                !controller.state.value.editing && !controller.state.value.busy
            }
            assertEquals(dot, controller.state.value.saved?.avatar?.pointer)
            assertEquals(1, remoteWrites.get())
            assertNull(runBlocking { storage.read() })
        } finally {
            compose.runOnIdle { controller.close() }
            runBlocking { storage.write(null) }
        }
    }

    @Test
    fun savedExpertSourceVerifiesItsBytesAndDoesNotAdmitAnOrdinaryImport() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val images = LocalImages(context)
        val bytes = png().bytesCopy()
        val storedId = images.importBytes(bytes)
        try {
            val expertId = UUID.nameUUIDFromBytes(
                "pointify-expert-own:".toByteArray() + images.normalizedPng(bytes)
            ).toString()
            val profile = SavedPointer(expertId, "Test Expert", PointerDesign(imageId = storedId))
            assertNotNull(localExpertAvatarSource(profile, images)?.expertReview)
            assertNull(
                localExpertAvatarSource(profile.copy(id = UUID.randomUUID().toString()), images)
            )
        } finally {
            images.remove(storedId)
        }
    }

    private fun png(): CommunityExpertMedia {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val encoded = try {
            ByteArrayOutputStream().use { bytes ->
                bitmap.eraseColor(android.graphics.Color.MAGENTA)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                bytes.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
        return CommunityExpertMedia("image/png", 16, 16, .5, .5, 1, 0, encoded)
    }

    private val dot = CommunityPointer(
        "Dot",
        android.graphics.Color.MAGENTA,
        android.graphics.Color.BLACK,
        24.0,
        0.0,
        1.0,
        .5,
        .5
    )
}
