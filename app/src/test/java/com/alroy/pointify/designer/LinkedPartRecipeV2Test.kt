package com.alroy.pointify.designer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkedPartRecipeV2Test {
    @Test
    fun keepsTheHotspotStillWhileBothColorsMove() {
        val bytes = LinkedPartRenderer.render(LinkedPartRecipe.decode(RECIPE))
        val frames = (0 until FRAME_COUNT).map { i ->
            val start = HEADER_BYTES + i * FRAME_BYTES
            bytes.copyOfRange(start, start + FRAME_BYTES).toList()
        }
        assertTrue(frames.distinct().size >= MIN_POSES)
        val alpha = (HOTSPOT * SIDE + HOTSPOT) * CHANNELS + CHANNELS - 1
        assertTrue(frames.all { it[alpha] == OPAQUE })
        for (color in listOf(SWING_RED, FLICKER_RED)) {
            val poses = frames.map { frame ->
                frame.chunked(CHANNELS).map { pixel -> pixel.first() == color }
            }
            assertTrue(poses.distinct().size >= MIN_POSES)
        }
    }

    @Test
    fun rejectsUnknownMotionPhaseAndDetachedAnchors() {
        val invalid = listOf(
            RECIPE.replace("flicker 2", "blur 2"),
            RECIPE.replace("flicker 2", "flicker 8"),
            RECIPE.replace("hotspot 9,9", "hotspot 9,13"),
            RECIPE.replace("9,13 #fb82a3", "9,14 #fb82a3")
        )
        val rejected = invalid.count {
            runCatching { LinkedPartRenderer.render(LinkedPartRecipe.decode(it)) }.isFailure
        }
        assertEquals(invalid.size, rejected)
    }

    private companion object {
        const val SIDE = 18
        const val HEADER_BYTES = 7
        const val FRAME_COUNT = 8
        const val CHANNELS = 4
        const val FRAME_BYTES = SIDE * SIDE * CHANNELS
        const val MIN_POSES = 3
        const val HOTSPOT = 9
        const val OPAQUE: Byte = -1
        const val SWING_RED: Byte = -18
        const val FLICKER_RED: Byte = -5
        const val RECIPE = """linked-v2
base #3d83ed 7,7 11,7 11,12 7,12
part swing 0 6,9 #ee9740 3,8 6,8 6,10 3,10
part flicker 2 9,13 #fb82a3 8,13 10,13 11,16 7,16
hotspot 9,9"""
    }
}
