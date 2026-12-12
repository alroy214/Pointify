package com.alroy.pointify.designer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.engine.CursorGif
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExpertCommunityCandidateTest {
    @Test
    fun onlyStagedExpertObjectsPreserveCanvasAlphaHotspotAndRawGifTiming() = runBlocking {
        val shelf = ExpertCommunityShelf()
        assertTrue(shelf.list().isEmpty())
        assertNull(shelf.find("expert:forged-portable-profile"))
        val expert = checkNotNull(ExpertRasterSession { sourcePng() }.generate("One outline"))
        assertTrue(shelf.list().isEmpty())
        shelf.stage(expert, animated = false)
        shelf.stage(expert, animated = true)
        val png = shelf.list().single { it.mime == "image/png" }
        val gif = shelf.list().single { it.mime == "image/gif" }
        val width = PointerRenderer.pixelSize(gif.design, PointerLimits.PREVIEW_DENSITY)
        assertEquals(width, png.canvasWidth)
        assertEquals(width, png.canvasHeight)
        assertEquals(width, gif.canvasWidth)
        assertEquals(width, gif.canvasHeight)
        val decoded = CursorGif.decode(gif.bytes().inputStream())
        assertTrue(decoded.exactTiming)
        assertEquals(6, gif.frameCount)
        assertEquals(900L, gif.cycleMs)
        assertEquals(gif.frameCount, decoded.encodedFrameCount)
        assertTrue(decoded.frames.all { frame -> frame.pixels.any { it == 0 } })
        assertTrue(gif.design.hotspotX in 0.49f..0.52f)
        assertTrue(gif.design.hotspotY in 0.49f..0.52f)
        shelf.stage(expert, animated = true)
        assertNull(shelf.find(gif.sourceId))
    }

    private fun sourcePng(): ByteArray {
        val image = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        return try {
            val paint = Paint().apply { color = Color.BLUE }
            Canvas(image).drawRect(18f, 10f, 46f, 38f, paint)
            ByteArrayOutputStream().use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally {
            image.recycle()
        }
    }
}
