package com.alroy.pointify.engine

import android.graphics.Bitmap
import android.graphics.Color
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StillImagePointerFramesTest {
    @Test
    fun fixedPulseCreatesDistinctFramesWithoutAlteringThePictureOrRequest() {
        val image = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED)
        }
        try {
            val request = PointerRequest(
                PointerDesign(imageId = "local-test", hotspotX = 0.25f, hotspotY = 0.75f),
                1f,
            )
            val clip = stillImagePointerFrames(request, image)
            assertEquals(stillImageScales.size, clip.frames.size)
            assertEquals(stillImageScales.size * STILL_IMAGE_FRAME_MS.toLong(), clip.encodedCycleMs)
            assertTrue(clip.frames.all { it.delayMs == STILL_IMAGE_FRAME_MS.toLong() })
            assertFalse(clip.frames[0].pixels.contentEquals(clip.frames[3].pixels))
            val hotspot = (clip.width * 0.25f).toInt() + (clip.height * 0.75f).toInt() * clip.width
            assertTrue(clip.frames.all { it.pixels[hotspot] == Color.RED })
            assertEquals(Color.RED, image.getPixel(0, 0))
            assertEquals(0.25f, request.design.hotspotX, 0f)
            assertEquals(0.75f, request.design.hotspotY, 0f)
        } finally {
            image.recycle()
        }
    }
}
