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

class LocalImages(private val context: Context) {
    private val folder = File(context.filesDir, "pointers").apply { mkdirs() }

    private fun file(id: String): File {
        require(id.matches(Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")))
        return File(folder, "$id.png")
    }

    fun get(id: String?): Bitmap? = id?.let { BitmapFactory.decodeFile(file(it).absolutePath) }

    internal fun contains(id: String): Boolean = runCatching { file(id).isFile }.getOrDefault(false)

    fun import(uri: Uri): String {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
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
        return importBytes(bytes)
    }

    fun exportBytes(id: String): ByteArray = file(id).let { f ->
        require(f.length() in 1..MAX_POINTER_IMAGE_BYTES.toLong()) { "Invalid stored image size" }
        val bytes = f.readBytes()
        decodeImage(bytes).recycle()
        bytes
    }

    fun remove(id: String) { file(id).delete() }

    fun clearAll(): Boolean {
        val children = folder.listFiles() ?: return !folder.exists()
        var success = true
        children.forEach { if (!it.deleteRecursively()) success = false }
        return success
    }

    fun importBytes(bytes: ByteArray): String {
        val bitmap = decodeImage(bytes)
        try {
            val id = UUID.randomUUID().toString()
            val output = file(id)
            // No user-controlled filenames or original encoded data are persisted.
            val temp = File.createTempFile("pointer-", ".tmp", folder)
            try {
                temp.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                check(temp.length() in 1..MAX_POINTER_IMAGE_BYTES.toLong()) { "Invalid normalized image" }
                check(!output.exists() && temp.renameTo(output)) { "Could not store image" }
                return id
            } finally {
                temp.delete()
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
            require(info.mimeType in setOf("image/png", "image/webp", "image/jpeg") &&
                width in 1..4096 && height in 1..4096) {
                "Choose PNG, WebP or JPEG up to 4096 pixels"
            }
            require(!info.isAnimated) { "Animated pointer images are not supported" }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            decoder.setOnPartialImageListener { false }
            val scale = minOf(1.0, 512.0 / maxOf(width, height))
            decoder.setTargetSize(
                (width * scale).roundToInt().coerceIn(1, 512),
                (height * scale).roundToInt().coerceIn(1, 512)
            )
        }
        try {
            require(bitmap.width in 1..512 && bitmap.height in 1..512) { "Invalid decoded image dimensions" }
            // Transparent backgrounds are supported, but a wholly invisible cursor is not.
            val row = IntArray(bitmap.width)
            var visible = false
            for (y in 0 until bitmap.height) {
                bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
                if (row.any { it ushr 24 >= 10 }) {
                    visible = true
                    break
                }
            }
            require(visible) { "Pointer image must contain visible pixels" }
            return bitmap
        } catch (error: Exception) {
            bitmap.recycle()
            throw error
        }
    }
}
