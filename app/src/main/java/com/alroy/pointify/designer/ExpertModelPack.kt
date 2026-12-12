package com.alroy.pointify.designer

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex

/** Both data files have to match the tested pair; supplied files are never executed. */
internal class ExpertModelPack private constructor(val diffusion: File, val alpha: File) {
    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private val diffusion = PackedFile(
            "sd_turbo_q4_0.gguf",
            1_847_909_248,
            "d069ef2b2d3d5c2465662d706c242a1016db56163c109bd7e3008a94cdd00359"
        )
        private val alpha = PackedFile(
            "u2netp.onnx",
            4_574_861,
            "309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8"
        )

        /** Call inside the runtime's exclusive ownership of the app-private model directory. */
        suspend fun verify(privateDirectory: File): ExpertModelPack? {
            val directory = privateDirectory.absoluteFile
            if (!directory.isDirectory || directory.canonicalFile != directory) return null
            return alpha.verifyIn(directory)?.let { alphaFile ->
                diffusion.verifyIn(directory)?.let { ExpertModelPack(it, alphaFile) }
            }
        }

        private data class PackedFile(val name: String, val length: Long, val sha256: String) {
            suspend fun verifyIn(directory: File): File? {
                val file = File(directory, name)
                if (file.canonicalFile != file || !file.isFile ||
                    file.length() != length
                ) {
                    return null
                }
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0L
                val withinBound = FileInputStream(file).use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (total <= length) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        digest.update(buffer, 0, read)
                    }
                    total == length
                }
                val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                return file.takeIf { withinBound && actual == sha256 }
            }
        }
    }
}

/** Native implementation must run both pinned models, emit PNG with alpha and honor cancellation. */
internal fun interface ExpertOfflineRuntime {
    suspend fun diffuseAndMask(description: String, pack: ExpertModelPack): ByteArray?
}

/** No implicit setup or network path. Only a separately provisioned, app-private pack is accepted. */
internal class PackedExpertRasterBackend(
    private val directory: File,
    private val ownership: Mutex = Mutex(),
    private val runtime: ExpertOfflineRuntime
) : ExpertRasterBackend {

    override suspend fun generate(description: String): ByteArray? {
        if (!ownership.tryLock()) return null
        try {
            return ExpertModelPack.verify(directory)?.let {
                runtime.diffuseAndMask(description, it)
            }
        } finally {
            ownership.unlock()
        }
    }
}
