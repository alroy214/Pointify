package com.alroy.pointify.core

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.roundToInt

/** A physical click marker. The legacy default remains inset from the physical top-left. */
internal object MicroPointer {
    private const val TIP_INSET = .06f
    private const val TAG_FRACTION = .13f
    private const val TAG_GRID = 7f
    private const val RIM_FRACTION = .16f
    private const val MIN_RIM_PX = .75f
    private val ink = Color.rgb(39, 34, 49)
    private val rim = Color.rgb(255, 249, 253)
    private const val MAX_ALPHA = 255

    fun tip(edge: Float, position: Float? = null): Float =
        edge * (position?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: TIP_INSET)

    fun pixelTip(edge: Float, position: Float?): Float = tip(edge, position).coerceAtMost(edge - 1f)

    @Suppress("MagicNumber") // Vertices are discrete cells in an original seven-cell tag.
    fun draw(canvas: Canvas, edge: Float, opacity: Float, x: Float, y: Float) {
        val length = edge * TAG_FRACTION
        val step = length / TAG_GRID
        val stroke = (length * RIM_FRACTION).coerceAtLeast(MIN_RIM_PX)
        val inset = stroke / 2f
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(
            if (x + length + inset >= edge) -1f else 1f,
            if (y + length + inset >= edge) -1f else 1f
        )
        val tag = Path().apply {
            moveTo(0f, 0f)
            lineTo(4 * step, 0f)
            lineTo(4 * step, step)
            lineTo(5 * step, step)
            lineTo(5 * step, 2 * step)
            lineTo(6 * step, 2 * step)
            lineTo(6 * step, 3 * step)
            lineTo(length, 3 * step)
            lineTo(length, 5 * step)
            lineTo(5 * step, 5 * step)
            lineTo(5 * step, length)
            lineTo(3 * step, length)
            lineTo(3 * step, 5 * step)
            lineTo(2 * step, 5 * step)
            lineTo(2 * step, 4 * step)
            lineTo(step, 4 * step)
            lineTo(step, 3 * step)
            lineTo(0f, 3 * step)
            close()
        }
        val opacityAlpha = (MAX_ALPHA * opacity).roundToInt()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = rim
            alpha = opacityAlpha
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.MITER
            strokeWidth = stroke
        }
        canvas.drawPath(tag, paint)
        paint.color = ink
        paint.alpha = opacityAlpha
        paint.style = Paint.Style.FILL
        canvas.drawPath(tag, paint)
        canvas.restore()
    }
}
