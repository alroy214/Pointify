package com.alroy.pointify.core

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.roundToInt

/** A physical top-left cursor tip. Its outline stays within the original square bitmap. */
internal object MicroPointer {
    private const val TIP_INSET = .06f
    private const val ARROW_FRACTION = .25f
    private const val MAX_ALPHA = 255

    fun tip(edge: Float): Float = edge * TIP_INSET

    @Suppress("MagicNumber") // Vertices are normalized artwork coordinates.
    fun draw(canvas: Canvas, edge: Float, opacity: Float) {
        val tip = tip(edge)
        val length = edge * ARROW_FRACTION
        val arrow = Path().apply {
            moveTo(tip, tip)
            lineTo(tip, tip + length)
            lineTo(tip + length * .35f, tip + length * .71f)
            lineTo(tip + length * .52f, tip + length * .98f)
            lineTo(tip + length * .70f, tip + length * .88f)
            lineTo(tip + length * .53f, tip + length * .61f)
            lineTo(tip + length * .92f, tip + length * .57f)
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
            strokeWidth = length * .12f
        }
        canvas.drawPath(arrow, paint)
    }
}
