package com.alroy.pointify.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.roundToInt

internal const val MAX_POINTER_IMAGE_BYTES = 8 * 1024 * 1024

internal enum class PointerImageSource(val marker: String) {
    Imported("imported-v1"),
    Generated("generated-v1")
}

class LocalImages(private val context: Context) {
    private val folder = File(context.filesDir, "pointers").apply { mkdirs() }

    private fun file(id: String): File {
        require(id.matches(Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")))
        return File(folder, "$id.png")
    }

    private fun sourceFile(id: String): File = File(folder, "${file(id).name}.source")

    internal fun source(id: String?): PointerImageSource? = runCatching {
        if (id == null || !contains(id)) return null
        val source = sourceFile(id)
        if (source.length() !in 1L..32L) return null
        val marker = source.readText()
        PointerImageSource.entries.singleOrNull { it.marker == marker }
    }.getOrNull()

    fun get(id: String?): Bitmap? = id?.let { BitmapFactory.decodeFile(file(it).absolutePath) }

    internal fun contains(id: String): Boolean = runCatching { file(id).isFile }.getOrDefault(false)

    fun import(uri: Uri): String {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(PointerLimits.IO_BUFFER_BYTES)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(n > 0 && out.size() + n <= MAX_POINTER_IMAGE_BYTES) {
                    "Image exceeds 8 MB or cannot be read"
                }
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        } ?: error("Image unavailable")
        return importUserBytes(bytes)
    }

    fun exportBytes(id: String): ByteArray = file(id).let { f ->
        require(f.length() in 1..MAX_POINTER_IMAGE_BYTES.toLong()) { "Invalid stored image size" }
        val bytes = f.readBytes()
        decodeImage(bytes).recycle()
        bytes
    }

    fun remove(id: String) {
        file(id).delete()
        sourceFile(id).delete()
    }

    fun clearAll(): Boolean {
        val children = folder.listFiles() ?: return !folder.exists()
        var success = true
        children.forEach { if (!it.deleteRecursively()) success = false }
        return success
    }

    fun importBytes(bytes: ByteArray): String = saveBytes(bytes, null)

    internal fun importUserBytes(bytes: ByteArray): String =
        saveBytes(bytes, PointerImageSource.Imported)

    internal fun saveGeneratedBytes(bytes: ByteArray): String =
        saveBytes(bytes, PointerImageSource.Generated)

    private fun saveBytes(bytes: ByteArray, source: PointerImageSource?): String {
        val bitmap = decodeImage(bytes)
        try {
            val id = UUID.randomUUID().toString()
            val output = file(id)
            // No user-controlled filenames or original encoded data are persisted.
            val temp = File.createTempFile("pointer-", ".tmp", folder)
            try {
                temp.outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, PointerLimits.PERCENT, it))
                }
                check(temp.length() in 1..MAX_POINTER_IMAGE_BYTES.toLong()) {
                    "Invalid normalized image"
                }
                check(!output.exists() && temp.renameTo(output)) { "Could not store image" }
                try {
                    if (source != null) sourceFile(id).writeText(source.marker)
                } catch (error: Exception) {
                    remove(id)
                    throw error
                }
                return id
            } finally {
                temp.delete()
            }
        } finally {
            bitmap.recycle()
        }
    }

    /** Normalize untrusted bytes without saving a local design or image. */
    internal fun normalizedPng(bytes: ByteArray): ByteArray {
        val bitmap = decodeImage(bytes)
        try {
            return ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, PointerLimits.PERCENT, it))
                it.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun decodeImage(bytes: ByteArray): Bitmap {
        require(bytes.size in 1..MAX_POINTER_IMAGE_BYTES) { "Invalid image size (maximum 8 MB)" }
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            require(
                info.mimeType in setOf("image/png", "image/webp", "image/jpeg") &&
                    width in 1..PointerLimits.MAX_SOURCE_IMAGE_DIMENSION &&
                    height in 1..PointerLimits.MAX_SOURCE_IMAGE_DIMENSION
            ) {
                "Choose PNG, WebP or JPEG up to 4096 pixels"
            }
            require(!info.isAnimated) { "Animated pointer images are not supported" }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            decoder.setOnPartialImageListener { false }
            val scale = minOf(
                1.0,
                PointerLimits.NORMALIZED_IMAGE_DIMENSION.toDouble() / maxOf(width, height)
            )
            decoder.setTargetSize(
                (width * scale).roundToInt().coerceIn(1, PointerLimits.NORMALIZED_IMAGE_DIMENSION),
                (height * scale).roundToInt().coerceIn(1, PointerLimits.NORMALIZED_IMAGE_DIMENSION)
            )
        }
        var accepted = false
        try {
            require(
                bitmap.width in 1..PointerLimits.NORMALIZED_IMAGE_DIMENSION &&
                    bitmap.height in 1..PointerLimits.NORMALIZED_IMAGE_DIMENSION
            ) {
                "Invalid decoded image dimensions"
            }
            // Transparent backgrounds are supported, but a wholly invisible cursor is not.
            val row = IntArray(bitmap.width)
            var visible = false
            for (y in 0 until bitmap.height) {
                bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
                if (row.any {
                        it ushr PointerLimits.ALPHA_SHIFT >= PointerLimits.MIN_VISIBLE_ALPHA
                    }
                ) {
                    visible = true
                    break
                }
            }
            require(visible) { "Pointer image must contain visible pixels" }
            accepted = true
            return bitmap
        } finally {
            if (!accepted) bitmap.recycle()
        }
    }
}
