package com.alroy.pointify.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.alroy.pointify.core.MicroPointer
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.core.PointerRequest

internal const val STILL_IMAGE_FRAME_MS = 150
internal val stillImageScales: List<Float> = listOf(1f, .94f, .86f, .82f, .86f, .94f)

/** Render a fixed effect into native cursor frames, without encoding a GIF or changing the image. */
internal fun stillImagePointerFrames(
    request: PointerRequest,
    image: Bitmap?,
    bakeOpacity: Boolean = false
): CursorGif.Clip {
    val edge = 64
    val validated = request.design.validated()
    // Native Apply supplies the selected opacity when uploading each frame.
    // The exported file has no later rendering step, so bake its opacity here.
    val design = if (bakeOpacity) validated else validated.copy(opacity = 1f)
    val source = PointerRenderer.render(
        design.copy(microPointer = false),
        edge / design.sizeDp,
        image
    )
    val width = source.bitmap.width
    val height = source.bitmap.height
    val (anchorX, anchorY) = animationAnchor(design, source)
    try {
        val target = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(target)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            val frames = stillImageScales.map { scale ->
                target.eraseColor(Color.TRANSPARENT)
                canvas.save()
                canvas.scale(scale, scale, anchorX, anchorY)
                canvas.drawBitmap(source.bitmap, 0f, 0f, paint)
                canvas.restore()
                // Native Apply draws the marker after final-density rasterization.
                if (bakeOpacity && design.microPointer) {
                    MicroPointer.draw(canvas, width.toFloat(), design.opacity, anchorX, anchorY)
                }
                CursorGif.Frame(
                    IntArray(width * height).also {
                        target.getPixels(it, 0, width, 0, 0, width, height)
                    },
                    STILL_IMAGE_FRAME_MS.toLong()
                )
            }
            return CursorGif.Clip(
                width,
                height,
                frames,
                frames.size,
                frames.size * STILL_IMAGE_FRAME_MS.toLong(),
                true
            )
        } finally {
            target.recycle()
        }
    } finally {
        source.bitmap.recycle()
    }
}

private fun animationAnchor(
    design: PointerDesign,
    source: PointerRenderer.Rendered
): Pair<Float, Float> {
    if (!design.microPointer) return source.x to source.y
    val x = MicroPointer.pixelTip(source.bitmap.width.toFloat(), design.microPointerX)
    val y = MicroPointer.pixelTip(source.bitmap.height.toFloat(), design.microPointerY)
    return x to y
}
