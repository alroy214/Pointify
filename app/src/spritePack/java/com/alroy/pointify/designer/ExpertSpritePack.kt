package com.alroy.pointify.designer

import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Fixed data-only official checkpoint, not a general-purpose URL downloader or archive extractor. */
internal object ExpertSpritePack {
    const val NAME = "m-p1-bd954d7-fp32.onnx"
    const val BYTES = 17_670_779L
    private const val SHA = "9463bbafc304d173488a736bfc1dac7c407883d8b792a5968fdb40637428e747"
    private const val SOURCE = "https://huggingface.co/AnticPan/mini-pixel-art/resolve/" +
        "bd954d7888f863e37a6af8846bb523bf6aec214f/m-p1/model.onnx"
    private const val CDN = "us.aws.cdn.hf.co"
    private const val HTTPS_PORT = 443
    private const val READ_TIMEOUT_MS = 8_000
    private const val DOWNLOAD_TIMEOUT_MS = 120_000L
    private const val SPACE_MARGIN = 1_000_000L
    private const val REDIRECT_MIN = 301
    private const val REDIRECT_MAX = 308
    private val lock = Mutex()

    internal class NoSpace : Exception()

    fun file(privateDirectory: File): File = File(privateDirectory, NAME)

    suspend fun available(privateDirectory: File): Boolean = withContext(Dispatchers.IO) {
        val file = file(privateDirectory)
        file.isFile && file.length() == BYTES && file.inputStream().use {
            digestBytes(it, BYTES, null) {} == SHA
        }
    }

    /** Invoke only after a person taps Download. Cancellation/failure always removes the stage. */
    suspend fun download(privateDirectory: File, progress: (Long) -> Unit) {
        withTimeout(DOWNLOAD_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                lock.withLock {
                    if (!available(privateDirectory)) {
                        check(privateDirectory.mkdirs() || privateDirectory.isDirectory)
                        if (privateDirectory.usableSpace < BYTES + SPACE_MARGIN) throw NoSpace()
                        val stage = File.createTempFile("sprite-model-", ".part", privateDirectory)
                        try {
                            downloadExact(stage, progress)
                            currentCoroutineContext().ensureActive()
                            Files.move(
                                stage.toPath(),
                                file(privateDirectory).toPath(),
                                ATOMIC_MOVE,
                                REPLACE_EXISTING
                            )
                        } finally {
                            Files.deleteIfExists(stage.toPath())
                        }
                    }
                }
            }
        }
    }

    private suspend fun downloadExact(stage: File, progress: (Long) -> Unit) {
        val start = open(URI(SOURCE))
        try {
            if (start.responseCode in REDIRECT_MIN..REDIRECT_MAX) {
                val uri = redirect(start.getHeaderField("Location") ?: error("Missing redirect"))
                val payload = open(uri)
                try {
                    writePayload(payload, stage, progress)
                } finally {
                    payload.disconnect()
                }
            } else {
                writePayload(start, stage, progress)
            }
        } finally {
            start.disconnect()
        }
    }

    private fun open(uri: URI): HttpsURLConnection =
        (uri.toURL().openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = READ_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            useCaches = false
            setRequestProperty("Accept-Encoding", "identity")
        }

    internal fun redirect(location: String): URI = URI(location).also {
        require(it.scheme == "https" && it.host == CDN && it.userInfo == null)
        require(
            (it.port == -1 || it.port == HTTPS_PORT) && it.fragment == null &&
                it.path.startsWith("/")
        )
    }

    private suspend fun writePayload(
        conn: HttpsURLConnection,
        stage: File,
        progress: (Long) -> Unit
    ) {
        check(conn.responseCode == HttpsURLConnection.HTTP_OK)
        check(conn.contentLengthLong == -1L || conn.contentLengthLong == BYTES)
        check(conn.contentEncoding == null || conn.contentEncoding == "identity")
        conn.inputStream.use { stream ->
            FileOutputStream(stage).use { output ->
                check(digestBytes(stream, BYTES, output, progress) == SHA)
                output.fd.sync()
            }
        }
    }

    internal suspend fun digestBytes(
        input: InputStream,
        length: Long,
        output: FileOutputStream?,
        progress: (Long) -> Unit
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        while (total < length) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), length - total).toInt())
            if (count <= 0) throw EOFException()
            digest.update(buffer, 0, count)
            output?.write(buffer, 0, count)
            total += count
            progress(total)
        }
        check(input.read() < 0)
        return digest.digest().toHexString()
    }
}
