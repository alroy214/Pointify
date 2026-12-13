package com.alroy.pointify.designer

import com.alroy.pointify.engine.CursorGif
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertLinkedMotionTest {
    @Test
    fun readyLocalResponseProducesEightExactFramesWithoutSendingOrApplying() = runBlocking {
        for (reply in RECIPES) {
            val provider = Provider(DesignerAvailability.READY, reply)
            val result = NanoLinkedMotion { provider }.create("A shape with a swinging part")
            val cursor = (result as LinkedMotionResult.Ready).cursor
            val clip = CursorGif.decode(cursor.gif.inputStream())
            assertEquals(8, clip.frames.size)
            assertTrue(clip.exactTiming)
            assertEquals(1, provider.requests)
            assertTrue(provider.closed)
            val anchor = cursor.anchorY * clip.width + cursor.anchorX
            assertTrue(clip.frames.all { it.pixels[anchor] == clip.frames[0].pixels[anchor] })
            assertTrue(clip.frames.all { it.delayMs == 130L && it.pixels[0] == 0 })
            assertFalse(clip.frames.all { it.pixels.contentEquals(clip.frames[0].pixels) })
        }
    }

    @Test
    fun unavailableAndUnusableRepliesDoNotCreateAnimation() = runBlocking {
        val notReady = Provider(DesignerAvailability.DOWNLOADABLE, RECIPES.first())
        assertEquals(
            LinkedMotionResult.Unavailable,
            NanoLinkedMotion { notReady }.create("Swing")
        )
        assertEquals(0, notReady.requests)
        assertTrue(notReady.closed)
        for (reply in listOf(
            "UNSUPPORTED",
            "invalid",
            RECIPES[0].replace("hotspot 5,5", "hotspot 8,10")
        )) {
            val provider = Provider(DesignerAvailability.READY, reply)
            assertEquals(
                LinkedMotionResult.Unsupported,
                NanoLinkedMotion {
                    provider
                }.create("Swing")
            )
            assertTrue(provider.closed)
        }
    }

    private class Provider(private val mode: DesignerAvailability, private val reply: String) :
        DesignerProvider {
        var requests = 0
        var closed = false

        override suspend fun availability() = mode
        override suspend fun download(onProgress: (Long) -> Unit): Unit =
            error("Unexpected download")
        override suspend fun generate(prompt: String): String {
            requests++
            return reply
        }
        override fun close() {
            closed = true
        }
    }

    private companion object {
        val RECIPES = listOf(
            """linked-v1
base #3d83ed 5,3 10,3 12,6 10,9 5,9 3,6
part #ee9740 7,10 9,10 9,12 10,14 10,15 6,15 6,14 7,12
hinge 8,10
hotspot 5,5""",
            """linked-v1
base #148b72 4,8 10,8 12,10 12,14 5,14 4,12
part #fb82a3 7,7 7,5 10,3 13,3 13,4 10,5 8,7
hinge 7,7
hotspot 5,10""",
            """linked-v1
base #e2b743 9,6 13,5 15,7 15,13 9,14
part #578bfc 8,10 5,10 3,8 2,8 2,9 5,12 8,12
hinge 8,11
hotspot 12,7"""
        )
    }
}
