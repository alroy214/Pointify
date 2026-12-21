package com.alroy.pointify.engine

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.animationKey
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.MicroPointer
import com.alroy.pointify.core.MicroPointerStyle
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.withSavedMicroCursor
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicroPointerRasterTest {
    @Test
    fun microTipIsPhysicalTopLeftAcrossDensitiesAndDoesNotChangeStoredHotspot() {
        val original = PointerDesign(hotspotX = .99f, hotspotY = .99f)
        listOf(.1f, 1f, 3f).forEach { density ->
            val normal = PointerRenderer.render(original, density)
            val explicitlyOff = PointerRenderer.render(original.copy(microPointer = false), density)
            val tagged = PointerRenderer.render(original.copy(microPointer = true), density)
            try {
                assertEquals(normal.x, explicitlyOff.x, 0f)
                assertEquals(normal.y, explicitlyOff.y, 0f)
                assertArrayEquals(pixels(normal.bitmap), pixels(explicitlyOff.bitmap))
                val side = tagged.bitmap.width
                assertEquals(normal.bitmap.width, side)
                assertEquals(MicroPointer.tip(side.toFloat()), tagged.x, 0f)
                assertEquals(tagged.x, tagged.y, 0f)
                assertTrue(tagged.x < normal.x)
                assertTrue(tagged.y < normal.y)
            } finally {
                normal.bitmap.recycle()
                explicitlyOff.bitmap.recycle()
                tagged.bitmap.recycle()
            }
        }
        assertEquals(.99f, original.hotspotX, 0f)
        assertEquals(.99f, original.hotspotY, 0f)
    }

    @Test
    fun localSnapshotRoundTripsButDefaultKeepsLegacyShapeAndAnimationSelection() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = StudioStore(context)
        val old = PointerDesign()
        val enabled = old.copy(microPointer = true)
        val legacy = store.encodeDraftSnapshot(old)
        assertFalse(legacy.contains("microPointer"))
        assertEquals(old, store.decodeDraftSnapshot(legacy))
        assertEquals(enabled, store.decodeDraftSnapshot(store.encodeDraftSnapshot(enabled)))
        assertEquals(animationKey(old), animationKey(enabled))
    }

    @Test
    fun explicitAxesMoveTheNativeTipAndResetPreservesTheOrdinaryHotspot() {
        val legacy = PointerDesign(hotspotX = .38f, hotspotY = .62f, microPointer = true)
        val moved = legacy.withClickX(.71f).withClickY(.41f)
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val rendered = PointerRenderer.render(moved.copy(imageId = "fixture"), 2f, image)
        try {
            val edge = rendered.bitmap.width.toFloat()
            assertEquals(edge * .71f, rendered.x, .01f)
            assertEquals(edge * .41f, rendered.y, .01f)
            assertTrue(
                rendered.bitmap.getPixel(rendered.x.toInt() + 1, rendered.y.toInt() + 1) != 0
            )
            assertEquals(legacy, moved.resetHotspot())
            assertEquals(.38f, moved.copy(microPointer = false).clickX, 0f)
            assertEquals(.62f, moved.copy(microPointer = false).clickY, 0f)
            val store = StudioStore(InstrumentationRegistry.getInstrumentation().targetContext)
            assertEquals(moved, store.decodeDraftSnapshot(store.encodeDraftSnapshot(moved)))
        } finally {
            rendered.bitmap.recycle()
            image.recycle()
        }
    }

    @Test
    fun miniTagStaysVisibleWithNativeHotspotAtEveryCorner() {
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            val design = PointerDesign(imageId = "transparent", microPointer = true)
            listOf(0f, 1f).forEach { x ->
                listOf(0f, 1f).forEach { y ->
                    assertMiniAtCorner(image, design.withClickX(x).withClickY(y), x, y)
                }
            }
        } finally {
            image.recycle()
        }
    }

    @Test
    fun roundedTagKeepsHotspotAndChangesOnlyItsOwnSize() {
        val design = PointerDesign(
            imageId = "00000000-0000-4000-8000-000000000001",
            microPointer = true,
            microPointerStyle = MicroPointerStyle.Rounded
        ).withClickX(.68f).withClickY(.12f)
        val source = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val rendered = PointerRenderer.render(design, 3f, source)
        val biggerDesign = design.copy(microPointerSize = .25f)
        val larger = PointerRenderer.render(biggerDesign, 3f, source)
        try {
            val edge = rendered.bitmap.width
            val pixels = pixels(rendered.bitmap)
            val marked = pixels.indices.filter { Color.alpha(pixels[it]) != 0 }
            assertTrue(marked.any { Color.red(pixels[it]) < 70 })
            assertTrue(marked.any { Color.red(pixels[it]) > 230 })
            val width = marked.maxOf { it % edge } - marked.minOf { it % edge } + 1
            val height = marked.maxOf { it / edge } - marked.minOf { it / edge } + 1
            assertTrue(width <= edge * .16f + 4)
            assertTrue(height <= edge * .16f + 4)
            assertEquals(edge, larger.bitmap.width)
            assertEquals(rendered.x, larger.x, 0f)
            assertEquals(rendered.y, larger.y, 0f)
            assertTrue(pixels(larger.bitmap).count { Color.alpha(it) > 0 } > marked.size)
            val store = StudioStore(InstrumentationRegistry.getInstrumentation().targetContext)
            assertEquals(
                biggerDesign,
                store.decodeDraftSnapshot(store.encodeDraftSnapshot(biggerDesign))
            )
            assertEquals(edge * .68f, rendered.x, .01f)
            assertEquals(edge * .12f, rendered.y, .01f)
        } finally {
            rendered.bitmap.recycle()
            larger.bitmap.recycle()
            source.recycle()
        }
    }

    @Test
    fun defaultArrowRetainsItsLegacyExtentAndReallyResizesAroundTheSameTip() {
        val source = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val arrow = PointerDesign(imageId = "arrow-test", microPointer = true)
        val sizes = listOf(
            arrow.copy(microPointerSize = .08f),
            arrow,
            arrow.copy(microPointerSize = .30f)
        )
        val rasters = sizes.map { PointerRenderer.render(it, 3f, source) }
        try {
            val (small, legacy, large) = rasters
            val heights = rasters.map { occupiedHeight(it.bitmap) }
            assertEquals(.22f, MicroPointer.sizeFraction(arrow), 0f)
            assertEquals(legacy.bitmap.width * .22f, heights[1].toFloat(), 3f)
            assertTrue(heights[0] < heights[1])
            assertTrue(heights[1] < heights[2])
            assertEquals(legacy.x, small.x, 0f)
            assertEquals(legacy.y, small.y, 0f)
            assertEquals(legacy.x, large.x, 0f)
            assertEquals(legacy.y, large.y, 0f)
        } finally {
            rasters.forEach { it.bitmap.recycle() }
            source.recycle()
        }
    }

    @Test
    fun savedStillArtStaysLocalAndMissingAssetFallsBackToArrow() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val images = LocalImages(context)
        val art = Bitmap.createBitmap(32, 16, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream()
        try {
            art.eraseColor(Color.CYAN)
            assertTrue(art.compress(Bitmap.CompressFormat.PNG, 100, bytes))
        } finally {
            art.recycle()
        }
        val id = images.importBytes(bytes.toByteArray())
        try {
            val saved = SavedPointer(
                "image",
                "Local image",
                PointerDesign(imageId = id, hotspotX = .75f, hotspotY = .25f)
            )
            val cursor = PointerDesign(microPointer = true).withClickX(.4f).withClickY(.4f)
            val selected = cursor.withSavedMicroCursor(saved)
            val store = StudioStore(context)
            val restored = store.decodeDraftSnapshot(store.encodeDraftSnapshot(selected))
            assertEquals(selected, restored)
            val local = PointerRenderer.renderLocal(restored, 3f, images)
            val export = PointerRenderer.render(restored, 3f)
            val normalArrow = PointerRenderer.render(cursor, 3f)
            images.remove(id)
            val fallback = PointerRenderer.renderLocal(restored, 3f, images)
            try {
                assertTrue(pixels(local.bitmap).contains(Color.CYAN))
                assertFalse(pixels(export.bitmap).contains(Color.CYAN))
                assertEquals(normalArrow.x, local.x, 0f)
                assertEquals(normalArrow.y, local.y, 0f)
                assertArrayEquals(pixels(normalArrow.bitmap), pixels(fallback.bitmap))
            } finally {
                listOf(local, export, normalArrow, fallback).forEach { it.bitmap.recycle() }
            }
        } finally {
            images.remove(id)
        }
    }

    private fun occupiedHeight(bitmap: Bitmap): Int {
        val edge = bitmap.width
        val data = pixels(bitmap)
        val visibleRows = data.indices.filter { Color.alpha(data[it]) > 0 }.map { it / edge }
        return visibleRows.last() - visibleRows.first() + 1
    }

    private fun assertMiniAtCorner(image: Bitmap, design: PointerDesign, x: Float, y: Float) {
        val rendered = PointerRenderer.render(design, 1f, image)
        try {
            val lastPixel = (rendered.bitmap.width - 1).toFloat()
            assertEquals(lastPixel * x, rendered.x, 0f)
            assertEquals(lastPixel * y, rendered.y, 0f)
            val nearX = if (x == 0f) 0..1 else (lastPixel.toInt() - 1)..lastPixel.toInt()
            val nearY = if (y == 0f) 0..1 else (lastPixel.toInt() - 1)..lastPixel.toInt()
            val tipIsVisible = nearX.any { px ->
                nearY.any { py -> Color.alpha(rendered.bitmap.getPixel(px, py)) > 0 }
            }
            assertTrue(tipIsVisible)
            // The exact returned coordinates must also be accepted as the Android icon hotspot.
            rendered.icon()
        } finally {
            rendered.bitmap.recycle()
        }
    }

    @Test
    fun animationMovesContentAroundTheFixedTagAndNativeSourceDoesNotBakeItIn() {
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            for (y in 27..37) for (x in 27..37) image.setPixel(x, y, Color.RED)
            val design = PointerDesign(imageId = "test-pattern")
            val tagged = PointerRequest(design.copy(microPointer = true), 1f)
            val exported = stillImagePointerFrames(tagged, image, bakeOpacity = true)
            val nativeSource = stillImagePointerFrames(tagged, image)
            val off = stillImagePointerFrames(PointerRequest(design, 1f), image, bakeOpacity = true)
            val marker = markerPixels(exported.frames.first().pixels, exported.width)
            assertTrue(marker.any { it ushr 24 != 0 })
            assertFalse(
                exported.frames.first().pixels.contentEquals(exported.frames[3].pixels)
            )
            exported.frames.forEach {
                assertArrayEquals(marker, markerPixels(it.pixels, exported.width))
            }
            (off.frames + nativeSource.frames).forEach {
                assertTrue(markerPixels(it.pixels, exported.width).all { p -> p == 0 })
            }
            // Raster generation must not burn any marker into the user's original image.
            assertTrue(markerPixels(pixels(image), image.width).all { it == 0 })
        } finally {
            image.recycle()
        }
    }

    private fun pixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private fun markerPixels(pixels: IntArray, width: Int): IntArray {
        val region = 21
        return IntArray(region * region) { i -> pixels[(i / region) * width + i % region] }
    }
}
