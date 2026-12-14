package com.alroy.pointify.designer

import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.engine.CursorGif
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Explicitly enabled only on real hardware with the real Android AICore service. */
@RunWith(AndroidJUnit4::class)
class RealNanoGifHardwareTest {
    @Test
    fun generateFromDistinctPromptsWithRealNano(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val realGifEnabled = InstrumentationRegistry.getArguments().getString("pointifyRealNanoGif")
        assumeTrue(realGifEnabled == "true")
        assertTrue(
            "Physical ARM64 Android is required",
            Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a"
        )
        val isVirtual = Build.FINGERPRINT.contains("generic") ||
            Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish")
        assertTrue("Do not run on a virtual device", !isVirtual)
        val status = NanoDesignerProvider().use { it.availability() }
        assertEquals("Actual AICore model must be ready", DesignerAvailability.READY, status)
        val output = File(instrumentation.targetContext.filesDir, "pointify-live-gif")
        check(output.isDirectory || output.mkdirs())
        val generator = NanoLinkedMotion()
        val attempts = PROMPTS.map { (label, description) ->
            val file = File(output, "$label.gif")
            if (file.exists()) check(file.delete())
            runCase(generator, label, description, file)
        }
        val passed = attempts.mapNotNull { it.second }
        assertTrue(
            "Every real request must produce a valid GIF: $attempts",
            passed.size == PROMPTS.size
        )
        assertEquals(
            "Distinct subjects must not reuse the same GIF",
            passed.size,
            passed.distinct().size
        )
    }

    private suspend fun runCase(
        generator: NanoLinkedMotion,
        label: String,
        description: String,
        file: File
    ): Pair<String, String?> {
        val result = generator.create(description)
        val digest = when (result) {
            is LinkedMotionResult.Ready -> {
                file.writeBytes(result.cursor.gif)
                try {
                    checkGif(result.cursor)
                } catch (e: IllegalArgumentException) {
                    Log.e(TAG, "Invalid decoded GIF for $label", e)
                    null
                }
            }
            else -> {
                Log.i(TAG, "$label: $result")
                null
            }
        }
        if (digest != null) Log.i(TAG, "$label: valid SHA-256 $digest")
        return label to digest
    }

    private fun checkGif(cursor: ExpertAnimatedCursor): String? {
        val clip = CursorGif.decode(cursor.gif.inputStream())
        val anchor = cursor.anchorY * clip.width + cursor.anchorX
        if (!clip.exactTiming || clip.frames.size < MIN_POSES ||
            !fixedHotspot(clip.frames.map { it.pixels }, anchor)
        ) {
            return null
        }
        val frameHashes = clip.frames.map { frame ->
            val data = ByteBuffer.allocate(frame.pixels.size * Int.SIZE_BYTES)
            frame.pixels.forEach(data::putInt)
            sha256(data.array())
        }
        val frames = clip.frames.map { it.pixels }
        val fixedVisible = fixedVisiblePixels(frames)
        return if (frameHashes.distinct().size >= MIN_POSES && fixedVisible >= MIN_POSES) {
            Log.i(TAG, "frame hashes=$frameHashes fixed visible pixels=$fixedVisible")
            sha256(cursor.gif)
        } else {
            null
        }
    }

    private fun fixedHotspot(frames: List<IntArray>, anchor: Int): Boolean {
        val first = frames.first()
        return anchor in first.indices && first[anchor] != 0 &&
            frames.all { anchor in it.indices && it[anchor] == first[anchor] }
    }

    private fun fixedVisiblePixels(frames: List<IntArray>): Int {
        val first = frames.first()
        return first.indices.count { i ->
            first[i] != 0 && frames.all { it[i] == first[i] }
        }
    }

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val TAG = "PointifyLiveGif"
        const val MIN_POSES = 3
        val PROMPTS = listOf(
            "dragon" to "A dragon cursor. Flap the wings while keeping its head and body still.",
            "flame" to "A candle cursor. Flicker the flame while keeping the candle still.",
            "clock" to "A grandfather clock cursor. Swing the pendulum while the case stays still."
        )
    }
}
