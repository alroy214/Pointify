package com.alroy.pointify.core

import android.graphics.*
import android.view.PointerIcon
import kotlin.math.roundToInt

object PointerRenderer {
    data class Rendered(val bitmap: Bitmap, val x: Float, val y: Float) {
        fun icon(): PointerIcon = PointerIcon.create(bitmap, x, y)
    }
    fun render(design: PointerDesign, density: Float, imported: Bitmap? = null): Rendered {
        val d = design.validated()
        val pixels = (d.sizeDp * density).roundToInt().coerceIn(16, 384)
        val bitmap = Bitmap.createBitmap(pixels, pixels, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (d.imageId != null) {
            requireNotNull(imported) { "Imported image missing" }
            val ratio = minOf(pixels.toFloat()/imported.width, pixels.toFloat()/imported.height)
            val w = imported.width*ratio; val h = imported.height*ratio
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = (d.opacity*255).roundToInt() }
            canvas.drawBitmap(imported, null, RectF((pixels-w)/2,(pixels-h)/2,(pixels+w)/2,(pixels+h)/2),paint)
            return Rendered(bitmap,(d.hotspotX*pixels).coerceAtMost(pixels-1f),(d.hotspotY*pixels).coerceAtMost(pixels-1f))
        }
        canvas.scale(pixels / 100f, pixels / 100f)
        val path = Path()
        fun polygon(vararg xy: Float) {
            path.moveTo(xy[0], xy[1]); for (i in 2 until xy.size step 2) path.lineTo(xy[i], xy[i+1]); path.close()
        }
        when(d.shape) {
            Shape.Arrow -> polygon(16f,12f,16f,78f,34f,61f,48f,90f,61f,83f,47f,55f,83f,54f)
            Shape.Dot -> path.addCircle(50f,50f,30f,Path.Direction.CW)
            Shape.Ring -> { path.addCircle(50f,50f,33f,Path.Direction.CW); path.addCircle(50f,50f,20f,Path.Direction.CCW) }
            Shape.Diamond -> polygon(50f,12f,88f,50f,50f,88f,12f,50f)
            Shape.Triangle -> polygon(50f,12f,88f,85f,12f,85f)
            Shape.Cross -> polygon(42f,12f,58f,12f,58f,42f,88f,42f,88f,58f,58f,58f,58f,88f,42f,88f,42f,58f,12f,58f,12f,42f,42f,42f)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
        fun colorWithOpacity(c: Int) = (c and 0xffffff) or (((Color.alpha(c)*d.opacity).roundToInt()) shl 24)
        paint.color = colorWithOpacity(d.fill); paint.style = Paint.Style.FILL; canvas.drawPath(path,paint)
        if(d.strokeDp > 0) { paint.color = colorWithOpacity(d.outline); paint.style = Paint.Style.STROKE; paint.strokeWidth = (d.strokeDp / d.sizeDp * 100f).coerceAtMost(16f); canvas.drawPath(path,paint) }
        return Rendered(bitmap,(d.hotspotX*pixels).coerceAtMost(pixels-1f),(d.hotspotY*pixels).coerceAtMost(pixels-1f))
    }
}
