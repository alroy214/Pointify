package com.alroy.pointify.designer

import android.graphics.BitmapFactory
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.PointerDesign
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EmbeddedSpriteBackendTest {
    @Test
    fun unsupportedWordsNeverReachTheModel() {
        val dictionary = mapOf("red" to 7, "dragon" to 13)
        val unknown =
            runCatching { EmbeddedSpriteSampler.caption("red unknown dragon", dictionary) }
        assertTrue(unknown.exceptionOrNull() is UnsupportedExpertPrompt)
        assertTrue(
            runCatching { EmbeddedSpriteSampler.caption("דרקון אדום", dictionary) }
                .exceptionOrNull() is UnsupportedExpertPrompt
        )
        val recognized = EmbeddedSpriteSampler.caption("red dragon", dictionary)
        assertEquals(7L, recognized[0])
        assertEquals(13L, recognized[1])
    }

    @Test
    fun publishableDraftCapturesItsSeedButReimportDoesNot() = runBlocking {
        assumeTrue(EmbeddedSpriteBackend.supports(Build.SUPPORTED_ABIS))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val session = ExpertRasterSession(EmbeddedSpriteBackend(context.assets))
        val draft = requireNotNull(session.generateForPublication("red dragon"))
        val recipe = requireNotNull(draft.recipe)
        assertTrue(recipe.seed in 0..0xffff_ffffL)
        assertEquals(2, recipe.tokens().count { it != 0L })
        val reimported = requireNotNull(ExpertRasterDraft.from(draft.previewBytes()))
        assertNull(reimported.recipe)
        val offlineOnly = ExpertRasterSession(ExpertRasterBackend { draft.previewBytes() })
        assertNull(offlineOnly.generateForPublication("red dragon"))
    }

    @Test
    fun actualEmbeddedAssetCreatesTransparentPngAndSixFrameGifWithFixedHotspot() = runBlocking {
        assumeTrue(EmbeddedSpriteBackend.supports(Build.SUPPORTED_ABIS))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val session = ExpertRasterSession(EmbeddedSpriteBackend(context.assets))
        val draft = requireNotNull(session.generate("red dragon"))
        val png = draft.previewBytes()
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
        try {
            assertEquals(18, bitmap.width)
            assertEquals(18, bitmap.height)
            assertEquals(0, bitmap.getPixel(0, 0))
            assertEquals(0, bitmap.getPixel(17, 17))
        } finally {
            bitmap.recycle()
        }
        val animation = ExpertGifPreview.from(draft)
        assertEquals(6, animation.clip.frames.size)
        assertTrue(animation.clip.frames.all { it.delayMs == 150L && it.pixels.first() == 0 })
        val hotspot = animation.withHotspot(PointerDesign())
        assertTrue(hotspot.hotspotX in 0.49f..0.55f)
        assertTrue(hotspot.hotspotY in 0.49f..0.55f)
    }
}
