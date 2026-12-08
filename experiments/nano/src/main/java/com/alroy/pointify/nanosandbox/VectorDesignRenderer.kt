package com.alroy.pointify.nanosandbox

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

/** Native rasterization of validated vector commands, with an explicit hotspot. */
internal object VectorDesignRenderer {
    data class Rendered(val bitmap: Bitmap, val hotspotX: Int, val hotspotY: Int)

    fun render(design: VectorDesign, density: Float): Rendered {
        require(density.isFinite() && density in 0.5f..8f)
        val pixels = (design.sizeDp * density + 0.5f).toInt().coerceIn(8, 512)
        val bitmap = Bitmap.createBitmap(pixels, pixels, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val scale = pixels.toFloat() / VectorDesignParser.GRID
        canvas.scale(scale, scale)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        for (layer in design.layers) {
            val path = Path().apply { fillType = Path.FillType.EVEN_ODD }
            for (cmd in layer.commands) when (cmd) {
                is VectorCommand.Move -> path.moveTo(cmd.x.toFloat(), cmd.y.toFloat())
                is VectorCommand.Line -> path.lineTo(cmd.x.toFloat(), cmd.y.toFloat())
                is VectorCommand.Quad -> path.quadTo(cmd.cx.toFloat(), cmd.cy.toFloat(), cmd.x.toFloat(), cmd.y.toFloat())
                is VectorCommand.Cubic -> path.cubicTo(cmd.c1x.toFloat(), cmd.c1y.toFloat(), cmd.c2x.toFloat(), cmd.c2y.toFloat(), cmd.x.toFloat(), cmd.y.toFloat())
                VectorCommand.Close -> path.close()
            }
            paint.color = 0xff000000.toInt() or layer.rgb
            canvas.drawPath(path, paint)
        }
        fun hotspot(value: Int) = (value * scale + 0.5f).toInt().coerceIn(0, pixels - 1)
        return Rendered(bitmap, hotspot(design.hotspotX), hotspot(design.hotspotY))
    }
}
