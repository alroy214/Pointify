package com.alroy.pointify

import android.util.Base64
import com.alroy.pointify.community.CommunityDesignPayload
import com.alroy.pointify.community.CommunityPointer
import com.alroy.pointify.community.CommunityStudioBridge
import com.alroy.pointify.community.DownloadedDesign
import com.alroy.pointify.community.LocalPublicationSource
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.ProfileFiles
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.Shape
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.validateProfileName
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** In-memory candidate only. Its host must never save or apply it implicitly. */
internal class NativeCommunityPreview(
    val title: String,
    val design: PointerDesign,
    image: ByteArray?
) {
    private val imageBytes = image?.copyOf()

    fun imageCopy(): ByteArray? = imageBytes?.copyOf()
}

/** Session-owned adapter; no account, network, or native pointer operations. */
internal class NativeCommunityStudioBridge(
    private val store: StudioStore,
    private val images: LocalImages,
    private val showPreview: (NativeCommunityPreview) -> Unit
) : CommunityStudioBridge {
    override suspend fun listSources(): List<LocalPublicationSource> = withContext(Dispatchers.IO) {
        store.states.first().saved.map { profile ->
            LocalPublicationSource(sourceRevision(profile), validateProfileName(profile.name))
        }
    }

    override suspend fun resolveReviewedSource(sourceId: String): CommunityDesignPayload =
        withContext(Dispatchers.IO) {
            val profile = requireNotNull(
                store.states.first().saved.firstOrNull {
                    it.id == sourceId.substringBeforeLast(':')
                }
            ) { "Reviewed design no longer exists" }
            val portable = ProfileFiles.encode(profile, images)
            require(reviewedSourceId(profile.id, portable) == sourceId) {
                "Design changed; review it again"
            }
            val json = JSONObject(portable.toString(Charsets.UTF_8))
            val image = if (json.isNull("image")) {
                null
            } else {
                Base64.decode(json.getString("image"), Base64.NO_WRAP)
            }
            // LocalImages already normalizes saved images to PNG. The transport
            // rejects an image over its size budget rather than silently changing it.
            CommunityDesignPayload(profile.design.toCommunityPointer(), image)
        }

    override suspend fun openValidatedPreview(design: DownloadedDesign) {
        val candidate = withContext(Dispatchers.IO) {
            val native = design.payload.pointer.toNativePointer()
            val image = design.payload.imageCopy()?.let(images::normalizedPng)
            // Recheck transport bounds after native image decoding/normalization.
            CommunityDesignPayload(design.payload.pointer, image)
            NativeCommunityPreview(validateProfileName(design.title), native, image)
        }
        withContext(Dispatchers.Main) { showPreview(candidate) }
    }

    private fun sourceRevision(profile: SavedPointer): String =
        reviewedSourceId(profile.id, ProfileFiles.encode(profile, images))
}

/** Bind the displayed choice to all portable design fields and embedded image bytes. */
internal fun reviewedSourceId(id: String, portableBytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(portableBytes)
    return id + ":" + digest.joinToString("") { "%02x".format(it) }
}

internal fun PointerDesign.toCommunityPointer(): CommunityPointer {
    require(this == validated()) { "Invalid local pointer bounds" }
    require(
        fill ushr PointerLimits.ALPHA_SHIFT == PointerLimits.OPAQUE_ALPHA &&
            outline ushr PointerLimits.ALPHA_SHIFT == PointerLimits.OPAQUE_ALPHA
    ) { "Pointer colors must be opaque" }
    return CommunityPointer(
        shape.name,
        fill,
        outline,
        sizeDp.toDouble(),
        strokeDp.toDouble(),
        opacity.toDouble(),
        hotspotX.toDouble(),
        hotspotY.toDouble()
    )
}

internal fun CommunityPointer.toNativePointer(): PointerDesign {
    val design = PointerDesign(
        shape = Shape.valueOf(shape),
        fill = fill,
        outline = outline,
        sizeDp = size.toFloat(),
        strokeDp = stroke.toFloat(),
        opacity = opacity.toFloat(),
        hotspotX = x.toFloat(),
        hotspotY = y.toFloat()
    )
    require(design == design.validated()) { "Invalid downloaded pointer bounds" }
    return design
}
