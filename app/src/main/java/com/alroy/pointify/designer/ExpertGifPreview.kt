package com.alroy.pointify.designer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.engine.CursorGif
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class ExpertGifPreview private constructor(
    val clip: CursorGif.Clip,
    private val anchorX: Int,
    private val anchorY: Int
) {
    fun withHotspot(existing: PointerDesign): PointerDesign = existing.copy(
        hotspotX = rendererHotspot(anchorX, clip.width),
        hotspotY = rendererHotspot(anchorY, clip.height)
    )

    fun bitmap(index: Int): Bitmap = Bitmap.createBitmap(
        clip.frames[index].pixels,
        clip.width,
        clip.height,
        Bitmap.Config.ARGB_8888
    )

    private fun rendererHotspot(anchor: Int, axis: Int): Float {
        val fitted = maxOf(clip.width, clip.height)
        return ((fitted - axis) * CENTER_FRACTION + anchor + CENTER_FRACTION) / fitted
    }

    companion object {
        private const val CENTER_FRACTION = .5f

        suspend fun from(draft: ExpertRasterDraft): ExpertGifPreview =
            withContext(Dispatchers.Default) {
                val encoded = draft.previewBytes()
                val source = checkNotNull(BitmapFactory.decodeByteArray(encoded, 0, encoded.size))
                val artifact = try {
                    val pixels = IntArray(source.width * source.height)
                    source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
                    ExpertCursorAnimation.export(
                        source.width,
                        source.height,
                        pixels,
                        ((source.width - 1) * CENTER_FRACTION).roundToInt(),
                        ((source.height - 1) * CENTER_FRACTION).roundToInt()
                    )
                } finally {
                    source.recycle()
                }
                ExpertGifPreview(
                    CursorGif.decode(artifact.gif.inputStream()),
                    artifact.anchorX,
                    artifact.anchorY
                )
            }
    }
}
