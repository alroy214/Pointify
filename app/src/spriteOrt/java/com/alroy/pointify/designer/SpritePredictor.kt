package com.alroy.pointify.designer

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.nio.LongBuffer

private const val TWO_BRANCHES = 2
private const val FLOATS = 1024
private const val CPU_THREADS = 4
private val imageShape = longArrayOf(2, 4, 16, 16)
private val timeShape = longArrayOf(2)
private val textShape = longArrayOf(2, 12)

internal suspend fun withSpritePredictor(
    model: ByteArray,
    prompt: LongArray,
    run: suspend (SpritePredictor) -> FloatArray
): FloatArray {
    val env = OrtEnvironment.getEnvironment()
    return OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(CPU_THREADS)
        options.setInterOpNumThreads(1)
        env.createSession(model, options).use { session ->
            check(session.inputNames == setOf("z", "t", "cap_ids"))
            OnnxTensor.createTensor(env, LongBuffer.wrap(prompt), textShape).use { ids ->
                run { z, t -> predict(env, session, ids, z, t) }
            }
        }
    }
}

private fun predict(
    env: OrtEnvironment,
    session: OrtSession,
    ids: OnnxTensor,
    z: FloatArray,
    t: Float
): FloatArray {
    val two = FloatArray(TWO_BRANCHES * FLOATS)
    repeat(TWO_BRANCHES) { branch -> z.copyInto(two, branch * FLOATS) }
    return OnnxTensor.createTensor(env, FloatBuffer.wrap(two), imageShape).use { data ->
        OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(
                FloatArray(TWO_BRANCHES) {
                    t
                }
            ),
            timeShape
        ).use { time ->
            session.run(mapOf("z" to data, "t" to time, "cap_ids" to ids)).use { result ->
                val floats = (result[0] as OnnxTensor).floatBuffer
                check(floats.remaining() == two.size)
                FloatArray(two.size).also { floats.get(it) }
            }
        }
    }
}

// Only the downloadable native backend implements fire motion.
@Suppress("UNUSED_PARAMETER", "FunctionOnlyReturningConstant")
internal fun spriteFlameMotion(subject: String): ExpertFlameMotion? = null
