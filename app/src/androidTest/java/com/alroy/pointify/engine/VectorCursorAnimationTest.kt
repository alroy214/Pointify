package com.alroy.pointify.engine

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.core.Shape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VectorCursorAnimationTest {
    @Test
    fun vectorPulseKeepsTransparentSurfaceAndExportsDistinctFrames() {
        val design = PointerDesign(shape = Shape.Arrow, hotspotX = .16f, hotspotY = .12f)
        val clip = stillImagePointerFrames(PointerRequest(design, 1f), null)
        assertEquals(64, clip.width)
        assertEquals(64, clip.height)
        assertEquals(List(6) { 150L }, clip.frames.map { it.delayMs })
        assertTrue(clip.frames.all { frame -> frame.pixels.any { Color.alpha(it) == 0 } })
        val gif = checkNotNull(encodeStudioAnimation(clip))
        val decoded = CursorGif.decode(gif.inputStream())
        assertEquals(clip.width, decoded.width)
        assertEquals(clip.height, decoded.height)
        assertTrue(decoded.frames.size >= 2)
    }
}
