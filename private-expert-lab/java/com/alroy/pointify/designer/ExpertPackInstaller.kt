package com.alroy.pointify.designer

import android.content.ContentResolver
import android.net.Uri
import android.os.StatFs
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

internal class ExpertPackInstaller(
    private val directory: File,
    private val resolver: ContentResolver,
    private val ownership: Mutex,
    private val engineBusy: () -> Boolean
) {
    /** Only a pack validated in private staging is renamed into place. No effective replacement. */
    suspend fun install(diffusion: Uri, alpha: Uri): Unit = exclusive {
        require(diffusion != alpha && diffusion.scheme == "content" && alpha.scheme == "content")
        require(!directory.exists())
        val parent = checkNotNull(directory.parentFile)
        cleanupExpertStaging(parent)
        check(StatFs(parent.path).availableBytes >= DIFFUSION_SIZE + ALPHA_SIZE + MIN_HEADROOM)
        val staged = Files.createTempDirectory(parent.toPath(), EXPERT_IMPORT_PREFIX).toFile()
        try {
            copyBounded(alpha, File(staged, ALPHA_NAME), ALPHA_SIZE)
            copyBounded(diffusion, File(staged, DIFFUSION_NAME), DIFFUSION_SIZE)
            checkNotNull(ExpertModelPack.verify(staged))
            currentCoroutineContext().ensureActive()
            check(!directory.exists() && staged.renameTo(directory))
        } finally {
            deleteExpertTree(staged)
        }
    }

    suspend fun remove(): Unit = exclusive {
        val parent = checkNotNull(directory.parentFile)
        cleanupExpertStaging(parent)
        if (directory.exists()) {
            check(directory.canonicalFile == directory.absoluteFile && directory.isDirectory)
            val tombstone = Files.createTempDirectory(
                parent.toPath(),
                EXPERT_REMOVAL_PREFIX
            ).toFile()
            check(tombstone.delete() && directory.renameTo(tombstone))
            deleteExpertTree(tombstone)
        }
    }

    private suspend fun exclusive(action: suspend () -> Unit): Unit = withContext(Dispatchers.IO) {
        check(ownership.tryLock())
        try {
            check(!engineBusy())
            action()
        } finally {
            ownership.unlock()
        }
    }

    private suspend fun copyBounded(uri: Uri, target: File, expected: Long) {
        val source = checkNotNull(resolver.openInputStream(uri))
        source.use { copyExpertModel(it, target, expected) }
    }

    companion object {
        const val DIFFUSION_SIZE = 1_847_909_248L
        const val ALPHA_SIZE = 4_574_861L
        const val DIFFUSION_NAME = "sd_turbo_q4_0.gguf"
        const val ALPHA_NAME = "u2netp.onnx"
        private const val MIN_HEADROOM = 64L * 1024 * 1024
    }
}

private const val BUFFER_BYTES = 64 * 1024

internal suspend fun copyExpertModel(input: InputStream, target: File, expected: Long) {
    require(expected > 0)
    target.outputStream().use { output ->
        val buffer = ByteArray(BUFFER_BYTES)
        var remaining = expected
        while (remaining > 0) {
            currentCoroutineContext().ensureActive()
            val wanted = minOf(remaining, buffer.size.toLong()).toInt()
            val count = input.read(buffer, 0, wanted)
            check(count in 1..wanted)
            output.write(buffer, 0, count)
            remaining -= count
        }
        check(input.read() < 0)
        output.fd.sync()
    }
}
