package com.alroy.pointify.designer.offline

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.io.File

/** Private experiment for the fingerprint-verified U²-NetP model, with no download or network. */
internal object U2NetPCursorAlpha {
    private const val MAX_IMAGE_BYTES = 4 * 1024 * 1024
    private const val DIFFUSION_SIDE = 256
    private const val CHANNEL_MAX = 255
    private const val PNG_QUALITY_PLACEHOLDER = 100

    fun cutoutNativeRgb(verifiedModel: File, source: ByteArray): ByteArray? {
        if (source.size != DIFFUSION_SIDE * DIFFUSION_SIDE * CursorMask.CHANNELS) return null
        val opaque = IntArray(DIFFUSION_SIDE * DIFFUSION_SIDE) { i ->
            val offset = i * CursorMask.CHANNELS
            Color.rgb(
                extract(source, offset),
                extract(source, offset + 1),
                extract(
                    source,
                    offset + 2
                )
            )
        }
        val bitmap = Bitmap.createBitmap(
            opaque,
            DIFFUSION_SIDE,
            DIFFUSION_SIDE,
            Bitmap.Config.ARGB_8888
        )
        val input = try {
            resizePixels(bitmap)
        } finally {
            bitmap.recycle()
        }
        return cutoutPixels(verifiedModel, input)
    }

    private fun extract(source: ByteArray, at: Int) = source[at].toInt() and CHANNEL_MAX

    private fun cutoutPixels(verifiedModel: File, rgb: IntArray): ByteArray? =
        CursorMask.modelInput(rgb)?.let { U2NetPMaskModel.predict(verifiedModel, it) }
            ?.let { CursorMask.apply(rgb, it) }
            ?.let(::encode)

    private fun resizePixels(image: Bitmap): IntArray {
        val side = CursorMask.SIDE
        val sized = Bitmap.createScaledBitmap(image, side, side, true)
        try {
            return IntArray(CursorMask.AREA).also { sized.getPixels(it, 0, side, 0, 0, side, side) }
        } finally {
            if (sized !== image) sized.recycle()
        }
    }

    private fun encode(pixels: IntArray): ByteArray? {
        val side = CursorMask.SIDE
        val result = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
        try {
            return ByteArrayOutputStream().use { bytes ->
                if (!result.compress(
                        Bitmap.CompressFormat.PNG,
                        PNG_QUALITY_PLACEHOLDER,
                        bytes
                    )
                ) {
                    return null
                }
                bytes.toByteArray().takeIf { it.size <= MAX_IMAGE_BYTES }
            }
        } finally {
            result.recycle()
        }
    }
}
