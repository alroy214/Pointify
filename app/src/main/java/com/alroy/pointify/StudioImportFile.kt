package com.alroy.pointify

internal sealed interface StudioImportResult {
    data class Image(val id: String) : StudioImportResult
    data object Profile : StudioImportResult
    class Gif(val bytes: ByteArray) : StudioImportResult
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
