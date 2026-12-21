package com.alroy.pointify.core

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.roundToInt

/** A physical top-left cursor tip. The legacy default remains inset from the physical top-left. */
internal object MicroPointer {
    private const val TIP_INSET = .06f
    private const val LEGACY_ARROW_FRACTION = .22f
    private const val OUTLINE_FRACTION = .055f
    private const val CORNER_ROUNDING = .10f
    private const val MAX_ALPHA = 255

    fun tip(edge: Float, position: Float? = null): Float =
        edge * (position?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: TIP_INSET)

    fun pixelTip(edge: Float, position: Float?): Float = tip(edge, position).coerceAtMost(edge - 1f)

    fun sizeFraction(design: PointerDesign): Float =
        sizeFraction(design.microPointerStyle, design.microPointerSize)

    fun sizeFraction(style: MicroPointerStyle, size: Float): Float {
        val bounded = size.coerceIn(MICRO_POINTER_SIZE_RANGE)
        return if (style == MicroPointerStyle.Arrow) {
            LEGACY_ARROW_FRACTION * (bounded / DEFAULT_MICRO_POINTER_SIZE)
        } else {
            bounded
        }
    }

    fun storedSize(style: MicroPointerStyle, fraction: Float): Float =
        if (style == MicroPointerStyle.Arrow) {
            (fraction / LEGACY_ARROW_FRACTION * DEFAULT_MICRO_POINTER_SIZE)
                .coerceIn(MICRO_POINTER_SIZE_RANGE)
        } else {
            fraction.coerceIn(MICRO_POINTER_SIZE_RANGE)
        }

    fun draw(
        canvas: Canvas,
        edge: Float,
        design: PointerDesign,
        x: Float,
        y: Float,
        privateImage: Bitmap? = null
    ) {
        if (design.microPointerStyle == MicroPointerStyle.Saved &&
            design.localMicroPointerImage != null
        ) {
            if (privateImage == null) {
                val arrow = design.copy(microPointerStyle = MicroPointerStyle.Arrow)
                drawArrow(canvas, edge, arrow, x, y)
            } else {
                drawLocalImage(canvas, edge, design, x, y, privateImage)
            }
        } else if (design.microPointerStyle == MicroPointerStyle.Arrow) {
            drawArrow(canvas, edge, design, x, y)
        } else {
            drawTag(canvas, edge, design, x, y)
        }
    }

    private fun drawLocalImage(
        canvas: Canvas,
        edge: Float,
        design: PointerDesign,
        x: Float,
        y: Float,
        bitmap: Bitmap
    ) {
        val source = requireNotNull(design.localMicroPointerImage)
        val length = edge * sizeFraction(design)
        val scale = length / maxOf(bitmap.width, bitmap.height)
        val width = bitmap.width * scale
        val height = bitmap.height * scale
        val left = x + (length - width) / 2f - length * source.hotspotX
        val top = y + (length - height) / 2f - length * source.hotspotY
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = (MAX_ALPHA * design.opacity * source.opacity).roundToInt()
        }
        canvas.drawBitmap(bitmap, null, RectF(left, top, left + width, top + height), paint)
    }

    @Suppress("MagicNumber") // Vertices are normalized artwork coordinates.
    private fun drawArrow(canvas: Canvas, edge: Float, design: PointerDesign, x: Float, y: Float) {
        val length = edge * sizeFraction(design)
        canvas.save()
        canvas.translate(x, y)
        val width = length * .69f
        val inset = length * OUTLINE_FRACTION / 2f
        canvas.scale(
            if (x + width + inset >= edge) -1f else 1f,
            if (y + length + inset >= edge) -1f else 1f
        )
        val arrow = Path().apply {
            moveTo(0f, 0f)
            lineTo(length * .69f, length * .59f)
            lineTo(length * .43f, length * .63f)
            lineTo(length * .59f, length * .93f)
            lineTo(length * .45f, length)
            lineTo(length * .28f, length * .70f)
            lineTo(length * .075f, length * .89f)
            close()
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            alpha = (MAX_ALPHA * design.opacity).roundToInt()
        }
        canvas.drawPath(arrow, paint)
        paint.apply {
            color = Color.BLACK
            alpha = (MAX_ALPHA * design.opacity).roundToInt()
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeWidth = length * OUTLINE_FRACTION
        }
        canvas.drawPath(arrow, paint)
        canvas.restore()
    }

    @Suppress("MagicNumber") // Two-cell wide top, one-cell wide stem and lightly rounded corners.
    private fun drawTag(canvas: Canvas, edge: Float, design: PointerDesign, x: Float, y: Float) {
        val length = edge * sizeFraction(design)
        val stroke = (length * .09f).coerceAtLeast(.75f)
        val inset = stroke / 2f
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(
            if (x + length + inset >= edge) -1f else 1f,
            if (y + length + inset >= edge) -1f else 1f
        )
        val tag = markerPath(design, length)
        val opacityAlpha = (MAX_ALPHA * design.opacity).roundToInt()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(250, 252, 221)
            alpha = opacityAlpha
        }
        canvas.drawPath(tag, paint)
        paint.color = Color.rgb(37, 39, 40)
        paint.alpha = opacityAlpha
        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = stroke
        canvas.drawPath(tag, paint)
        canvas.restore()
    }

    private fun markerPath(design: PointerDesign, length: Float): Path {
        val half = length / 2f
        val rounding = length * CORNER_ROUNDING
        return when (design.microPointerStyle) {
            MicroPointerStyle.Dot -> Path().apply { addCircle(half, half, half, Path.Direction.CW) }
            MicroPointerStyle.Diamond -> Path().apply {
                moveTo(half, 0f)
                lineTo(length, half)
                lineTo(half, length)
                lineTo(0f, half)
                close()
            }
            MicroPointerStyle.Saved -> PointerRenderer.microSilhouette(
                requireNotNull(design.microPointerSavedShape),
                length
            )
            else -> roundedPath(length, half, rounding)
        }
    }

    private fun roundedPath(length: Float, half: Float, rounding: Float): Path = Path().apply {
        moveTo(0f, 0f)
        lineTo(length - rounding, 0f)
        quadTo(length, 0f, length, rounding)
        lineTo(length, half - rounding)
        quadTo(length, half, length - rounding, half)
        lineTo(half + rounding, half)
        quadTo(half, half, half, half + rounding)
        lineTo(half, length - rounding)
        quadTo(half, length, half - rounding, length)
        lineTo(rounding, length)
        quadTo(0f, length, 0f, length - rounding)
        close()
    }
}
