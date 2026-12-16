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
import kotlinx.coroutines.withContext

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
    private const val STAGE_PREFIX = "sprite-model-"
    private const val STAGE_SUFFIX = ".part"
    private const val SPACE_MARGIN = 1_000_000L
    private const val REDIRECT_MIN = 301
    private const val REDIRECT_MAX = 308

    internal class NoSpace : Exception()

    fun file(privateDirectory: File): File = File(privateDirectory, NAME)

    suspend fun available(privateDirectory: File): Boolean = withContext(Dispatchers.IO) {
        val file = file(privateDirectory)
        file.isFile && file.length() == BYTES && file.inputStream().use {
            digestBytes(it, BYTES, null) {} == SHA
        }
    }

    /** DownloadManager receives only the immutable source or its existing allowlisted TLS CDN. */
    fun downloadSource(): URI {
        val source = URI(SOURCE)
        val connection = open(source)
        return try {
            when (val code = connection.responseCode) {
                in REDIRECT_MIN..REDIRECT_MAX -> redirect(
                    connection.getHeaderField("Location") ?: error("Missing redirect")
                )
                HttpsURLConnection.HTTP_OK -> source
                else -> error("Model source response: $code")
            }
        } finally {
            connection.disconnect()
        }
    }

    /** A complete system transfer is still untrusted until the private file is verified. */
    suspend fun install(privateDirectory: File, input: InputStream) {
        check(privateDirectory.mkdirs() || privateDirectory.isDirectory)
        privateDirectory.listFiles().orEmpty().filter {
            it.name.startsWith(STAGE_PREFIX) && it.name.endsWith(STAGE_SUFFIX)
        }.forEach { Files.deleteIfExists(it.toPath()) }
        if (privateDirectory.usableSpace < BYTES + SPACE_MARGIN) throw NoSpace()
        val stage = File.createTempFile(STAGE_PREFIX, STAGE_SUFFIX, privateDirectory)
        try {
            writeVerified(stage, input, BYTES, SHA)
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

    internal suspend fun writeVerified(stage: File, input: InputStream, bytes: Long, sha: String) {
        FileOutputStream(stage).use { output ->
            check(digestBytes(input, bytes, output) {} == sha)
            output.fd.sync()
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
