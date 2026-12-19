package com.alroy.pointify.core

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.roundToInt

/** A physical top-left cursor tip. The legacy default remains inset from the physical top-left. */
internal object MicroPointer {
    private const val TIP_INSET = .06f
    private const val ARROW_FRACTION = .22f
    private const val OUTLINE_FRACTION = .055f
    private const val MAX_ALPHA = 255

    fun tip(edge: Float, position: Float? = null): Float =
        edge * (position?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: TIP_INSET)

    fun pixelTip(edge: Float, position: Float?): Float = tip(edge, position).coerceAtMost(edge - 1f)

    @Suppress("MagicNumber") // Vertices are normalized artwork coordinates.
    fun draw(canvas: Canvas, edge: Float, opacity: Float, x: Float, y: Float) {
        val length = edge * ARROW_FRACTION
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
            alpha = (MAX_ALPHA * opacity).roundToInt()
        }
        canvas.drawPath(arrow, paint)
        paint.apply {
            color = Color.BLACK
            alpha = (MAX_ALPHA * opacity).roundToInt()
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeWidth = length * OUTLINE_FRACTION
        }
        canvas.drawPath(arrow, paint)
        canvas.restore()
    }
}
