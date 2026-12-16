package com.alroy.pointify.designer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.staticCompositionLocalOf
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.engine.CursorGif
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val LocalExpertCommunityReview = staticCompositionLocalOf<ExpertCommunityShelf?> { null }

/** Activity-owned, nonpersistent, bounded source list. It accepts no imports or profile markers. */
internal class ExpertCommunityShelf {
    private val entries = linkedMapOf<String, ExpertCommunityCandidate>()

    suspend fun stage(draft: ExpertRasterDraft, animated: Boolean): Boolean {
        val candidate = withContext(Dispatchers.Default) {
            ExpertCommunityCandidate.make(draft, animated)
        }
        synchronized(entries) {
            entries[candidate.mime] = candidate
        }
        return true
    }

    fun list(): List<ExpertCommunityCandidate> = synchronized(entries) { entries.values.toList() }

    fun find(sourceId: String): ExpertCommunityCandidate? = synchronized(entries) {
        entries.values.firstOrNull { it.sourceId == sourceId }
    }
}

internal class ExpertCommunityCandidate private constructor(
    val mime: String,
    val canvasWidth: Int,
    val canvasHeight: Int,
    val design: PointerDesign,
    val frameCount: Int,
    val cycleMs: Long,
    private val encoded: ByteArray,
    private val localSource: ByteArray
) {
    val sourceId = "expert:" + UUID.randomUUID()
    fun bytes(): ByteArray = encoded.copyOf()
    fun editableSource(): ByteArray = localSource.copyOf()

    companion object {
        private const val CENTER = .5f
        private const val PNG_QUALITY = 100
        private const val BYTE_CAP = 262_144
        private const val IMAGE_MARKER = "expert-publication"

        /** Render only accepted local generation through the same cursor canvas as Pointify preview. */
        fun make(draft: ExpertRasterDraft, animated: Boolean): ExpertCommunityCandidate {
            val bytes = draft.previewBytes()
            val raw = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            val design = PointerDesign(hotspotX = CENTER, hotspotY = CENTER)
            val rendered = try {
                PointerRenderer.render(
                    design.copy(imageId = IMAGE_MARKER),
                    PointerLimits.PREVIEW_DENSITY,
                    raw
                )
            } finally {
                raw.recycle()
            }
            return try {
                if (animated) makeGif(rendered, design, bytes) else makePng(rendered, design, bytes)
            } finally {
                rendered.bitmap.recycle()
            }
        }

        private fun makePng(
            rendered: PointerRenderer.Rendered,
            design: PointerDesign,
            localSource: ByteArray
        ): ExpertCommunityCandidate {
            val bitmap = rendered.bitmap
            val encoded = ByteArrayOutputStream().use { stream ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, stream))
                stream.toByteArray()
            }
            require(encoded.size in 1..BYTE_CAP && ExpertRasterDraft.from(encoded) != null)
            return ExpertCommunityCandidate(
                "image/png",
                bitmap.width,
                bitmap.height,
                design,
                1,
                0L,
                encoded,
                localSource
            )
        }

        private fun makeGif(
            rendered: PointerRenderer.Rendered,
            design: PointerDesign,
            localSource: ByteArray
        ): ExpertCommunityCandidate {
            val bitmap = rendered.bitmap
            val width = bitmap.width
            val height = bitmap.height
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            val artifact = ExpertCursorAnimation.export(
                width,
                height,
                pixels,
                rendered.x.toInt(),
                rendered.y.toInt()
            )
            val clip = CursorGif.decode(artifact.gif.inputStream())
            require(
                artifact.gif.size in 1..BYTE_CAP && clip.width == width && clip.height == height &&
                    clip.exactTiming
            )
            // Match the existing GIF player: hotspot is the center of the anchor cell.
            val hot = design.copy(
                hotspotX = (artifact.anchorX + CENTER) / width,
                hotspotY = (artifact.anchorY + CENTER) / height
            )
            return ExpertCommunityCandidate(
                "image/gif",
                width,
                height,
                hot,
                clip.encodedFrameCount,
                clip.encodedCycleMs,
                artifact.gif,
                localSource
            )
        }
    }
}
