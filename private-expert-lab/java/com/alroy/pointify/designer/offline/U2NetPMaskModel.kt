package com.alroy.pointify.designer.offline

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer

/** CPU-only wrapper for the exact private U²-NetP model. */
internal object U2NetPMaskModel {
    private const val MODEL_BYTES = 4_574_861L
    private const val INPUT = "input.1"
    private const val FUSED_MASK = "1959"
    private val side = CursorMask.SIDE.toLong()
    private val inputShape = longArrayOf(1, CursorMask.CHANNELS.toLong(), side, side)
    private val outputShape = longArrayOf(1, 1, side, side)

    fun predict(verifiedModel: File, input: FloatArray): FloatArray? {
        if (verifiedModel.length() != MODEL_BYTES ||
            input.size != CursorMask.CHANNELS * CursorMask.AREA
        ) {
            return null
        }
        val env = OrtEnvironment.getEnvironment()
        return OrtSession.SessionOptions().use { options ->
            options.setInterOpNumThreads(1)
            options.setIntraOpNumThreads(2)
            env.createSession(verifiedModel.absolutePath, options).use { session ->
                runModel(env, session, input)
            }
        }
    }

    private fun runModel(env: OrtEnvironment, session: OrtSession, input: FloatArray): FloatArray? {
        if (session.inputNames != setOf(INPUT) || FUSED_MASK !in session.outputNames) return null
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(input), inputShape).use { tensor ->
            session.run(mapOf(INPUT to tensor), setOf(FUSED_MASK)).use { outputs ->
                (outputs.get(FUSED_MASK).orElse(null) as? OnnxTensor)?.let(::copyMask)
            }
        }
    }

    private fun copyMask(output: OnnxTensor): FloatArray? {
        if (!output.info.shape.contentEquals(outputShape)) return null
        return output.floatBuffer?.takeIf { it.remaining() == CursorMask.AREA }
            ?.let { data -> FloatArray(CursorMask.AREA).also { data.get(it) } }
    }
}
