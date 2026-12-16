package com.alroy.pointify

import com.alroy.pointify.core.MAX_POINTER_IMAGE_BYTES
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.ProfileFiles
import com.alroy.pointify.engine.CursorGif
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

internal sealed interface StudioImportResult {
    data class Image(val id: String) : StudioImportResult
    data object Profile : StudioImportResult
    data class Gif(val clip: CursorGif.Clip) : StudioImportResult
}

internal enum class StudioImportKind { Image, Profile, Gif }

private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
private val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())
private val riff = "RIFF".encodeToByteArray()
private val webp = "WEBP".encodeToByteArray()
private val gif87 = "GIF87a".encodeToByteArray()
private val gif89 = "GIF89a".encodeToByteArray()
private const val WEBP_OFFSET = 8

/** Provider MIME types and filenames are not reliable. Decoders still validate the full input. */
internal fun studioImportKind(bytes: ByteArray): StudioImportKind = when {
    bytes.matchesHeader(gif87) || bytes.matchesHeader(gif89) -> StudioImportKind.Gif
    bytes.matchesHeader(png) || bytes.matchesHeader(jpeg) ||
        (
            bytes.matchesHeader(
                riff
            ) && bytes.matchesHeader(webp, WEBP_OFFSET)
            ) -> StudioImportKind.Image
    else -> StudioImportKind.Profile
}

private fun ByteArray.matchesHeader(header: ByteArray, offset: Int = 0): Boolean =
    size >= offset + header.size && header.indices.all { this[it + offset] == header[it] }

private const val IMPORT_HEADER_BYTES = 12

// Matches the existing cursor GIF decoder's transfer limit on the integration line.
internal const val STUDIO_GIF_IMPORT_MAX_BYTES = 256 * 1024

internal data class StudioImportInput(val kind: StudioImportKind, val bytes: ByteArray)

internal class StudioImportLimitFailure(val kind: StudioImportKind) : IOException()

/** Classify by bytes before reading a provider stream up to the matching format ceiling. */
internal fun InputStream.readStudioImportInput(): StudioImportInput {
    val header = ByteArray(IMPORT_HEADER_BYTES)
    var headerSize = 0
    while (headerSize < header.size) {
        val count = readImportChunk(header, headerSize, header.size - headerSize)
        if (count < 0) break
        headerSize += count
    }
    val kind = studioImportKind(header.copyOf(headerSize))
    val limit = when (kind) {
        StudioImportKind.Gif -> STUDIO_GIF_IMPORT_MAX_BYTES
        StudioImportKind.Image -> MAX_POINTER_IMAGE_BYTES
        StudioImportKind.Profile -> ProfileFiles.MAX_BYTES
    }
    val out = ByteArrayOutputStream()
    out.write(header, 0, headerSize)
    val buffer = ByteArray(PointerLimits.IO_BUFFER_BYTES)
    var size = headerSize
    while (true) {
        // Read no more than one extra byte to distinguish exact limit from overflow.
        val count = readImportChunk(buffer, 0, minOf(buffer.size, limit - size + 1))
        if (count < 0) break
        if (count > limit - size) throw StudioImportLimitFailure(kind)
        out.write(buffer, 0, count)
        size += count
    }
    return StudioImportInput(kind, out.toByteArray())
}

private fun InputStream.readImportChunk(buffer: ByteArray, offset: Int, size: Int): Int =
    read(buffer, offset, size).also {
        if (it == 0) throw IOException("File stream stalled")
    }
