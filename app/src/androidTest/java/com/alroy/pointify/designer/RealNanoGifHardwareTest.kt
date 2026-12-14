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
        assumeTrue(InstrumentationRegistry.getArguments().getString("pointifyRealNanoGif") == "true")
        assertTrue("Physical ARM64 Android is required", Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a")
        assertTrue("Do not run on a virtual device", !Build.FINGERPRINT.contains("generic") &&
            !Build.HARDWARE.contains("ranchu") && !Build.HARDWARE.contains("goldfish"))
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
        assertTrue("Every real request must produce a valid GIF: $attempts", passed.size == PROMPTS.size)
        assertEquals("Distinct subjects must not reuse the same GIF", passed.size, passed.distinct().size)
    }

    private suspend fun runCase(
        generator: NanoLinkedMotion,
        label: String,
        description: String,
        file: File
    ): Pair<String, String?> {
        val result = generator.create(description)
        if (result !is LinkedMotionResult.Ready) {
            Log.i(TAG, "$label: $result")
            return label to null
        }
        file.writeBytes(result.cursor.gif)
        val digest = try {
            checkGif(result.cursor)
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Invalid decoded GIF for $label", e)
            return label to null
        }
        if (digest == null) return label to null
        Log.i(TAG, "$label: valid SHA-256 $digest")
        return label to digest
    }

    private fun checkGif(cursor: ExpertAnimatedCursor): String? {
        val clip = CursorGif.decode(cursor.gif.inputStream())
        if (!clip.exactTiming || clip.frames.size < MIN_POSES) return null
        val anchor = cursor.anchorY * clip.width + cursor.anchorX
        val first = clip.frames.first().pixels
        if (first[anchor] == 0 || clip.frames.any { it.pixels[anchor] != first[anchor] }) return null
        val frameHashes = clip.frames.map { frame ->
            val data = ByteBuffer.allocate(frame.pixels.size * Int.SIZE_BYTES)
            frame.pixels.forEach(data::putInt)
            sha256(data.array())
        }
        val fixedVisible = first.indices.count { i ->
            first[i] != 0 && clip.frames.all { it.pixels[i] == first[i] }
        }
        if (frameHashes.distinct().size < MIN_POSES || fixedVisible < MIN_POSES) return null
        Log.i(TAG, "frame hashes=$frameHashes fixed visible pixels=$fixedVisible")
        return sha256(cursor.gif)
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
