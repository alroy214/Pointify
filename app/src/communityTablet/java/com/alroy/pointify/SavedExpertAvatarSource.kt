package com.alroy.pointify

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.alroy.pointify.community.CommunityExpertMedia
import com.alroy.pointify.community.LocalPublicationSource
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.SavedPointer
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.math.roundToInt

internal const val SAVED_EXPERT_AVATAR_PREFIX = "avatar-expert:"
private const val AVATAR_MAX_EDGE = 128

/** Match the existing saveOwnExpertRaster identity against the actual local PNG. */
internal fun localExpertAvatarSource(
    profile: SavedPointer,
    images: LocalImages
): LocalPublicationSource? {
    val imageId = profile.design.imageId ?: return null
    return runCatching {
        val original = images.exportBytes(imageId)
        val expected = UUID.nameUUIDFromBytes(
            "pointify-expert-own:".toByteArray() + original
        ).toString()
        if (profile.id != expected) return@runCatching null
        val pointer = profile.design.toCommunityPointer()
        val source = requireNotNull(BitmapFactory.decodeByteArray(original, 0, original.size))
        try {
            val scale = minOf(1f, AVATAR_MAX_EDGE.toFloat() / maxOf(source.width, source.height))
            val width = (source.width * scale).roundToInt().coerceAtLeast(1)
            val height = (source.height * scale).roundToInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(source, width, height, true)
            val encoded = try {
                ByteArrayOutputStream().use {
                    check(scaled.compress(Bitmap.CompressFormat.PNG, 100, it))
                    it.toByteArray()
                }
            } finally {
                if (scaled !== source) scaled.recycle()
            }
            LocalPublicationSource(
                SAVED_EXPERT_AVATAR_PREFIX + profile.id,
                profile.name,
                CommunityExpertMedia(
                    "image/png",
                    width,
                    height,
                    pointer.x,
                    pointer.y,
                    1,
                    0,
                    encoded
                )
            )
        } finally {
            source.recycle()
        }
    }.getOrNull()
}
