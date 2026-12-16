package com.alroy.pointify

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val MAX_FAVORITE_PNG_BYTES = 262_144
private const val MAX_FAVORITE_IMAGES = 12
private val favoriteHash = Regex("[0-9a-f]{64}")

internal data class ExpertImageFavoriteKey(val publicId: String, val digest: String) {
    init {
        require(favoriteHash.matches(publicId) && favoriteHash.matches(digest))
    }

    val filename: String get() = "$publicId-$digest.png"

    fun verify(bytes: ByteArray) {
        require(bytes.size in 1..MAX_FAVORITE_PNG_BYTES)
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes)
        val expected = digest.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        require(MessageDigest.isEqual(expected, actual))
    }
}

/** Personal offline image copies only; no connection to owned, editable or published cursors. */
internal class ExpertImageFavorites(private val directory: File) {
    val changes = revision.asStateFlow()

    suspend fun list(): List<ExpertImageFavoriteKey> = access { keys() }

    suspend fun add(key: ExpertImageFavoriteKey, png: ByteArray) = access {
        key.verify(png)
        guestPngBounds(png)
        val target = File(directory, key.filename)
        if (!target.exists()) {
            check(keys().size < MAX_FAVORITE_IMAGES)
            check(directory.isDirectory || directory.mkdirs())
            writeFavorite(target, png)
            revision.value += 1
        }
    }

    suspend fun read(key: ExpertImageFavoriteKey): ByteArray = access {
        val file = File(directory, key.filename)
        require(file.length() in 1L..MAX_FAVORITE_PNG_BYTES.toLong())
        file.readBytes().also(key::verify)
    }

    suspend fun remove(key: ExpertImageFavoriteKey) = access {
        AtomicFile(File(directory, key.filename)).delete()
        check(!File(directory, key.filename).exists())
        revision.value += 1
    }

    private fun keys(): List<ExpertImageFavoriteKey> =
        directory.list().orEmpty().asSequence().filter { favoriteFilename.matches(it) }
            .sorted().take(MAX_FAVORITE_IMAGES).map {
                ExpertImageFavoriteKey(
                    it.substringBefore('-'),
                    it.substringAfter('-').removeSuffix(".png")
                )
            }.toList()

    private suspend fun <T> access(action: () -> T): T =
        withContext(Dispatchers.IO) { lock.withLock { action() } }

    private companion object {
        val lock = Mutex()
        val revision = MutableStateFlow(0)
        val favoriteFilename = Regex("[0-9a-f]{64}-[0-9a-f]{64}\\.png")
    }
}

private fun writeFavorite(target: File, png: ByteArray) {
    val atomic = AtomicFile(target)
    val stream = atomic.startWrite()
    try {
        stream.write(png)
        atomic.finishWrite(stream)
    } catch (failure: IOException) {
        atomic.failWrite(stream)
        throw failure
    }
}
