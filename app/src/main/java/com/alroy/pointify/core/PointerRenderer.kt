package com.alroy.pointify.core

import android.graphics.*
import android.view.PointerIcon
import kotlin.math.roundToInt

object PointerRenderer {
    data class Rendered(val bitmap: Bitmap, val x: Float, val y: Float) {
        fun icon(): PointerIcon = PointerIcon.create(bitmap, x, y)
    }
    fun effectiveDensity(density: Float, external: Boolean, scale: Float): Float =
        (if (density.isFinite() && density > 0f) density else 1f) *
            (if (external && scale.isFinite()) scale.coerceIn(.25f, 2f) else 1f)

    fun profileDensity(density: Float, external: Boolean, tabletScale: Float, externalScale: Float): Float =
        effectiveDensity(density, true, if (external) externalScale else tabletScale)

    fun pixelSize(design: PointerDesign, density: Float): Int =
        (design.validated().sizeDp * density).roundToInt().coerceIn(8, 384)

    fun render(design: PointerDesign, density: Float, imported: Bitmap? = null): Rendered {
        val d = design.validated()
        val pixels = pixelSize(design, density)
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
            Shape.ClassicArrow -> polygon(18f,10f,18f,78f,33f,64f,46f,91f,57f,86f,44f,59f,66f,57f)
            Shape.SlimArrow -> polygon(20f,11f,25f,81f,40f,66f,54f,90f,63f,84f,49f,60f,72f,55f)
            Shape.LinkHand -> path.apply {
                moveTo(47f,10f)
                quadTo(54f,10f,54f,18f); lineTo(54f,42f)
                quadTo(63f,37f,67f,46f); quadTo(75f,43f,79f,53f)
                quadTo(87f,53f,87f,63f); quadTo(87f,78f,76f,90f)
                lineTo(48f,90f); quadTo(35f,76f,23f,61f)
                quadTo(20f,54f,27f,52f); quadTo(32f,50f,40f,60f)
                lineTo(40f,18f); quadTo(40f,10f,47f,10f); close()
            }
            Shape.TextBeam -> polygon(30f,17f,70f,17f,70f,25f,54f,25f,54f,75f,70f,75f,70f,83f,
                30f,83f,30f,75f,46f,75f,46f,25f,30f,25f)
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
