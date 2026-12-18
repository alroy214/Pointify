package com.alroy.pointify.core

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.roundToInt

/** A physical top-left cursor tip. The legacy default remains inset from the physical top-left. */
internal object MicroPointer {
    private const val TIP_INSET = .06f
    private const val ARROW_FRACTION = .25f
    private const val MAX_ALPHA = 255

    fun tip(edge: Float, position: Float? = null): Float =
        edge * (position?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: TIP_INSET)

    fun pixelTip(edge: Float, position: Float?): Float = tip(edge, position).coerceAtMost(edge - 1f)

    @Suppress("MagicNumber") // Vertices are normalized artwork coordinates.
    fun draw(canvas: Canvas, edge: Float, opacity: Float, x: Float, y: Float) {
        val length = edge * ARROW_FRACTION
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(if (x + length > edge) -1f else 1f, if (y + length > edge) -1f else 1f)
        val arrow = Path().apply {
            moveTo(0f, 0f)
            lineTo(0f, length)
            lineTo(length * .28f, length * .72f)
            lineTo(length * .50f, length * 1.02f)
            lineTo(length * .66f, length * .92f)
            lineTo(length * .46f, length * .62f)
            lineTo(length * .78f, length * .58f)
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
            strokeWidth = length * .08f
        }
        canvas.drawPath(arrow, paint)
        canvas.restore()
    }
}
