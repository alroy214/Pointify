package com.alroy.pointify.designer.offline

import android.os.Build
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** Unmounted lab binding. Native library and models are not distributed by this source. */
internal object SdTurboCpu {
    private const val MAX_PROMPT_BYTES = 1_200
    private val worker = Executors.newSingleThreadExecutor()
    private val sequence = AtomicLong()
    private val active = AtomicBoolean()
    private val libraryPresent by lazy {
        Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" &&
            runCatching { System.loadLibrary("pointify_expert_probe") }.isSuccess
    }

    val available: Boolean get() = libraryPresent
    val busy: Boolean get() = active.get()

    suspend fun generate(model: File, description: String, seed: Long): ByteArray? {
        val prompt = description.trim().encodeToByteArray()
        if (!libraryPresent || prompt.size !in 1..MAX_PROMPT_BYTES ||
            !active.compareAndSet(false, true)
        ) {
            return null
        }
        val token = sequence.incrementAndGet()
        return suspendCancellableCoroutine { result ->
            result.invokeOnCancellation { cancelNative(token) }
            worker.execute {
                try {
                    if (!result.isActive) return@execute
                    val rgb = runCatching {
                        generateRgbNative(
                            token,
                            model.absolutePath.encodeToByteArray(),
                            prompt,
                            seed
                        )
                    }.getOrNull()
                    if (result.isActive) result.resume(rgb)
                } finally {
                    active.set(false)
                }
            }
        }
    }

    private external fun generateRgbNative(
        token: Long,
        model: ByteArray,
        prompt: ByteArray,
        seed: Long
    ): ByteArray?
    private external fun cancelNative(token: Long)
}
