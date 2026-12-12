package com.alroy.pointify.designer

import java.nio.ByteBuffer

private const val PREDICTED_VALUES = 2048

internal suspend fun withSpritePredictor(
    model: ByteArray,
    prompt: LongArray,
    run: suspend (SpritePredictor) -> FloatArray
): FloatArray {
    val data = ByteBuffer.allocateDirect(model.size)
    data.put(model).rewind()
    val ids = IntArray(prompt.size) { prompt[it].toInt() }
    return run { z, t ->
        FloatArray(PREDICTED_VALUES).also { check(SpriteNative.predict(data, z, t, ids, it) == 0) }
    }
}

internal object SpriteNative {
    init {
        System.loadLibrary("pointify_sprite")
    }

    external fun predict(
        weights: ByteBuffer,
        z: FloatArray,
        time: Float,
        ids: IntArray,
        out: FloatArray
    ): Int
}
