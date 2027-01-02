package com.alroy.pointify.core

import java.io.File
import java.io.IOException

internal enum class PointerImageSource(val marker: String) {
    Imported("imported-v1"),
    Generated("generated-v1")
}

private const val MAX_SOURCE_MARKER_BYTES = 32L

internal class PointerImageOrigins(private val folder: File) {
    private fun file(id: String) = File(folder, "$id.png.source")

    fun read(id: String): PointerImageSource? {
        val source = file(id)
        if (source.length() !in 1L..MAX_SOURCE_MARKER_BYTES) return null
        val marker = source.readText()
        return PointerImageSource.entries.singleOrNull { it.marker == marker }
    }

    fun write(id: String, source: PointerImageSource) = file(id).writeText(source.marker)

    fun remove(id: String) {
        file(id).delete()
    }
}

internal fun LocalImages.source(id: String?): PointerImageSource? =
    if (id != null && contains(id)) runCatching { origins.read(id) }.getOrNull() else null

internal fun LocalImages.importUserBytes(bytes: ByteArray): String =
    saveWithOrigin(bytes, PointerImageSource.Imported)

internal fun LocalImages.saveGeneratedBytes(bytes: ByteArray): String =
    saveWithOrigin(bytes, PointerImageSource.Generated)

private fun LocalImages.saveWithOrigin(bytes: ByteArray, source: PointerImageSource): String {
    val id = importBytes(bytes)
    try {
        origins.write(id, source)
    } catch (error: IOException) {
        remove(id)
        throw error
    }
    return id
}

/** A descriptive label only. Publication still requires its separately verified receipt. */
internal fun isGeneratedImageLabel(
    source: PointerImageSource?,
    hasExpertReceipt: Boolean
): Boolean = source != PointerImageSource.Imported &&
    (hasExpertReceipt || source == PointerImageSource.Generated)
