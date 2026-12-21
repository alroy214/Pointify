package com.alroy.pointify.core

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.PointerIcon
import androidx.compose.ui.graphics.asAndroidPath
import kotlin.math.roundToInt

object PointerRenderer {
    private const val VECTOR_VIEWPORT = 100f
    private const val NATIVE_ARROW_VIEWPORT = 24f
    private const val MAX_ALPHA = 255
    private const val RGB_MASK = 0xffffff
    private const val ALPHA_SHIFT = 24
    private const val MAX_VECTOR_STROKE = 16f

    data class Rendered(val bitmap: Bitmap, val x: Float, val y: Float) {
        fun icon(): PointerIcon = PointerIcon.create(bitmap, x, y)
    }
    fun effectiveDensity(density: Float, external: Boolean, scale: Float): Float =
        (if (density.isFinite() && density > 0f) density else 1f) *
            (if (external && scale.isFinite()) scale.coerceIn(PointerLimits.DISPLAY_SCALE) else 1f)

    fun profileDensity(
        density: Float,
        external: Boolean,
        tabletScale: Float,
        externalScale: Float
    ): Float = effectiveDensity(density, true, if (external) externalScale else tabletScale)

    fun pixelSize(design: PointerDesign, density: Float): Int =
        (design.validated().sizeDp * density).roundToInt().coerceIn(
            PointerLimits.MIN_BITMAP_PX,
            PointerLimits.MAX_BITMAP_PX
        )

    fun render(design: PointerDesign, density: Float, imported: Bitmap? = null): Rendered =
        renderWithLocalMicro(design, density, imported, null)

    internal fun renderWithLocalMicro(
        design: PointerDesign,
        density: Float,
        imported: Bitmap?,
        privateMicroImage: Bitmap?
    ): Rendered {
        val d = design.validated()
        val pixels = pixelSize(design, density)
        val bitmap = Bitmap.createBitmap(pixels, pixels, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (d.imageId != null) {
            drawImported(canvas, d, pixels, requireNotNull(imported) { "Imported image missing" })
        } else {
            canvas.scale(pixels / VECTOR_VIEWPORT, pixels / VECTOR_VIEWPORT)
            drawVector(canvas, d, shapePath(d.shape))
        }
        if (d.microPointer) {
            val edge = pixels.toFloat()
            val x = MicroPointer.pixelTip(edge, d.microPointerX)
            val y = MicroPointer.pixelTip(edge, d.microPointerY)
            MicroPointer.draw(Canvas(bitmap), edge, d, x, y, privateMicroImage)
            return Rendered(bitmap, x, y)
        }
        return Rendered(
            bitmap,
            (d.hotspotX * pixels).coerceAtMost(pixels - 1f),
            (d.hotspotY * pixels).coerceAtMost(pixels - 1f)
        )
    }

    internal fun renderLocal(design: PointerDesign, density: Float, images: LocalImages): Rendered {
        val base = images.get(design.imageId)
        var micro: Bitmap? = null
        try {
            if (design.microPointer) micro = images.microPointerImage(design)
            return renderWithLocalMicro(design, density, base, micro)
        } finally {
            base?.recycle()
            micro?.recycle()
        }
    }

    private fun drawImported(canvas: Canvas, d: PointerDesign, pixels: Int, imported: Bitmap) {
        val ratio = minOf(pixels.toFloat() / imported.width, pixels.toFloat() / imported.height)
        val w = imported.width * ratio
        val h = imported.height * ratio
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha =
                (d.opacity * MAX_ALPHA).roundToInt()
        }
        canvas.drawBitmap(
            imported,
            null,
            RectF((pixels - w) / 2, (pixels - h) / 2, (pixels + w) / 2, (pixels + h) / 2),
            paint
        )
    }

    internal fun microSilhouette(shape: Shape, size: Float): Path {
        val path = shapePath(shape)
        val bounds = RectF()
        path.computeBounds(bounds, true)
        val scale = size / maxOf(bounds.width(), bounds.height())
        path.offset(-bounds.left, -bounds.top)
        path.transform(Matrix().apply { setScale(scale, scale) })
        return path
    }

    // These literals are vector artwork coordinates, not configuration or model limits.
    // Keep their exact geometry readable and editable as a single path definition.
    @Suppress("MagicNumber")
    private fun shapePath(shape: Shape): Path {
        val path = Path()
        when (shape) {
            Shape.Arrow -> path.polygon(
                16f, 12f, 16f, 78f, 34f, 61f, 48f, 90f, 61f, 83f, 47f, 55f, 83f, 54f
            )
            Shape.ClassicArrow -> path.polygon(
                18f, 10f, 18f, 78f, 33f, 64f, 46f, 91f, 57f, 86f, 44f, 59f, 66f, 57f
            )
            Shape.SlimArrow -> path.polygon(
                20f, 11f, 25f, 81f, 40f, 66f, 54f, 90f, 63f, 84f, 49f, 60f, 72f, 55f
            )
            Shape.ModernDex -> {
                // Geometry adapted from AOSP pointer_arrow_vector.xml.
                // Copyright 2024 The Android Open Source Project.
                // Licensed under Apache License, Version 2.0:
                // https://www.apache.org/licenses/LICENSE-2.0
                // Distributed on an AS IS BASIS, WITHOUT WARRANTIES OR CONDITIONS
                // OF ANY KIND, either express or implied.
                val source = androidx.compose.ui.graphics.vector.PathParser()
                    .parsePathString(
                        "M16.34 11.18 6.77 4.02a1.78 1.78 0 0 0-1.88-.17" +
                            "c-.63.31-1 .91-1 1.6l.01 11.96c0 .9.6 1.46 1.15 1.67" +
                            "a1.74 1.74 0 0 0 1.98-.45l2.96-3.19c.3-.32.7-.52 1.13-.56" +
                            "l4.33-.47a1.8 1.8 0 0 0 .89-3.23z"
                    )
                    .toPath()
                val nativePath = source.asAndroidPath()
                val scale = VECTOR_VIEWPORT / NATIVE_ARROW_VIEWPORT
                nativePath.transform(Matrix().apply { setScale(scale, scale) })
                path.addPath(nativePath)
            }
            Shape.LinkHand -> path.apply {
                moveTo(47f, 10f)
                quadTo(54f, 10f, 54f, 18f)
                lineTo(54f, 42f)
                quadTo(63f, 37f, 67f, 46f)
                quadTo(75f, 43f, 79f, 53f)
                quadTo(87f, 53f, 87f, 63f)
                quadTo(87f, 78f, 76f, 90f)
                lineTo(48f, 90f)
                quadTo(35f, 76f, 23f, 61f)
                quadTo(20f, 54f, 27f, 52f)
                quadTo(32f, 50f, 40f, 60f)
                lineTo(40f, 18f)
                quadTo(40f, 10f, 47f, 10f)
                close()
            }
            Shape.TextBeam -> path.polygon(
                30f, 17f, 70f, 17f, 70f, 25f, 54f, 25f, 54f, 75f, 70f, 75f, 70f, 83f,
                30f, 83f, 30f, 75f, 46f, 75f, 46f, 25f, 30f, 25f
            )
            Shape.Dot -> path.addCircle(50f, 50f, 30f, Path.Direction.CW)
            Shape.Ring -> {
                path.addCircle(50f, 50f, 33f, Path.Direction.CW)
                path.addCircle(50f, 50f, 20f, Path.Direction.CCW)
            }
            Shape.Diamond -> path.polygon(50f, 12f, 88f, 50f, 50f, 88f, 12f, 50f)
            Shape.Triangle -> path.polygon(50f, 12f, 88f, 85f, 12f, 85f)
            Shape.Cross -> path.polygon(
                42f, 12f, 58f, 12f, 58f, 42f, 88f, 42f, 88f, 58f, 58f, 58f, 58f, 88f, 42f,
                88f, 42f, 58f, 12f, 58f, 12f, 42f, 42f, 42f
            )
        }
        return path
    }

    private fun drawVector(canvas: Canvas, d: PointerDesign, path: Path) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeJoin = Paint.Join.ROUND
            strokeCap =
                Paint.Cap.ROUND
        }
        fun colorWithOpacity(c: Int) =
            (c and RGB_MASK) or (((Color.alpha(c) * d.opacity).roundToInt()) shl ALPHA_SHIFT)
        paint.color = colorWithOpacity(d.fill)
        paint.style = Paint.Style.FILL
        canvas.drawPath(path, paint)
        if (d.strokeDp >
            0
        ) {
            paint.color = colorWithOpacity(d.outline)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth =
                (d.strokeDp / d.sizeDp * VECTOR_VIEWPORT).coerceAtMost(MAX_VECTOR_STROKE)
            canvas.drawPath(path, paint)
        }
    }
    private fun Path.polygon(vararg xy: Float) {
        moveTo(xy[0], xy[1])
        for (i in 2 until xy.size step 2) lineTo(xy[i], xy[i + 1])
        close()
    }
}
