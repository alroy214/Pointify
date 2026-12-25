package com.alroy.pointify

import android.util.Base64
import com.alroy.pointify.community.CommunityDesignPayload
import com.alroy.pointify.community.CommunityExpertMedia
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
import com.alroy.pointify.core.matchesArchiveRaster
import com.alroy.pointify.core.saveGeneratedBytes
import com.alroy.pointify.core.saveProfile
import com.alroy.pointify.core.validateProfileName
import com.alroy.pointify.designer.CommunityExpertRecipe
import com.alroy.pointify.designer.ExpertCommunityCandidate
import com.alroy.pointify.designer.ExpertCommunityShelf
import com.alroy.pointify.designer.ExpertLocalName
import com.alroy.pointify.designer.ExpertRasterDraft
import com.alroy.pointify.designer.SpriteRecipeV2
import com.alroy.pointify.designer.retain
import com.alroy.pointify.engine.CursorGif
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** In-memory candidate only. Its host must never save or apply it implicitly. */
internal class NativeCommunityPreview(
    val title: String,
    val design: PointerDesign,
    image: ByteArray?,
    val animation: CursorGif.Clip? = null,
    val exactRaster: Boolean = false
) {
    private val imageBytes = image?.copyOf()

    fun imageCopy(): ByteArray? = imageBytes?.copyOf()
}

private val SavedPointer.isVectorAvatarSource: Boolean
    get() = design.imageId == null && design.localMicroPointerImage == null

/** Session-owned adapter; no account, network, or native pointer operations. */
internal class NativeCommunityStudioBridge(
    private val store: StudioStore,
    private val images: LocalImages,
    private val shelf: ExpertCommunityShelf?,
    private val showPreview: (NativeCommunityPreview) -> Unit
) : CommunityStudioBridge {
    override suspend fun listSources(): List<LocalPublicationSource> = withContext(Dispatchers.IO) {
        val vectors = store.states.first().saved.filter {
            it.design.imageId == null
        }.map { profile ->
            LocalPublicationSource(sourceRevision(profile), validateProfileName(profile.name))
        }
        vectors + shelf?.list().orEmpty().filter { it.mime == "image/png" }.map { candidate ->
            LocalPublicationSource(
                candidate.sourceId,
                expertPublicTitle(candidate.mime),
                candidate.asCommunityMedia()
            )
        }
    }

    override suspend fun listAvatarSources(): List<LocalPublicationSource> =
        withContext(Dispatchers.IO) {
            store.states.first().saved.filter { it.isVectorAvatarSource }.mapNotNull { profile ->
                val pointer = runCatching { profile.design.toCommunityPointer() }.getOrNull()
                if (pointer == null) return@mapNotNull null
                LocalPublicationSource(
                    sourceRevision(profile),
                    validateProfileName(profile.name),
                    avatarPointer = pointer
                )
            }
        }

    override suspend fun resolveAvatarSource(sourceId: String): CommunityDesignPayload =
        withContext(Dispatchers.IO) {
            val profile = requireNotNull(
                store.states.first().saved.singleOrNull {
                    it.id == sourceId.substringBeforeLast(':') && it.isVectorAvatarSource
                }
            ) { "Choose a current vector-only design" }
            require(sourceRevision(profile) == sourceId) { "Design changed; choose again" }
            CommunityDesignPayload(profile.design.toCommunityPointer(), null)
        }

    suspend fun reviewStudioVector(expected: SavedPointer): LocalPublicationSource? =
        withContext(Dispatchers.IO) {
            store.states.first().saved.singleOrNull { it == expected && it.canPublishFromStudio }
                ?.let { source ->
                    LocalPublicationSource(
                        "studio:" + sourceRevision(source),
                        validateProfileName(source.name)
                    )
                }
        }

    override suspend fun resolveReviewedSource(sourceId: String): CommunityDesignPayload =
        withContext(Dispatchers.IO) {
            if (sourceId.startsWith("expert:")) {
                val candidate =
                    requireNotNull(shelf?.find(sourceId)) { "Review the current Expert image" }
                return@withContext CommunityDesignPayload(
                    candidate.design.toCommunityPointer(),
                    null,
                    candidate.asCommunityMedia()
                )
            }
            val revision = sourceId.removePrefix("studio:")
            val profile = requireNotNull(
                store.states.first().saved.firstOrNull {
                    it.id == revision.substringBeforeLast(':')
                }
            ) { "Reviewed design no longer exists" }
            require(revision == sourceId || profile.canPublishFromStudio) {
                "Design is no longer eligible"
            }
            val portable = ProfileFiles.encode(profile, images)
            require(reviewedSourceId(profile.id, portable) == revision) {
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

    override suspend fun saveOwnExpertPublication(
        sourceId: String,
        payload: CommunityDesignPayload
    ) {
        val candidate = checkNotNull(shelf?.find(sourceId)) { "Review the current Expert image" }
        val media = checkNotNull(payload.expertMedia)
        require(candidate.mime == "image/png" && media.mime == candidate.mime)
        require(candidate.design.toCommunityPointer() == payload.pointer)
        require(candidate.bytes().contentEquals(media.bytesCopy()))
        saveOwnExpertRaster(candidate.editableSource(), candidate.design)
    }

    suspend fun saveOwnExpertRecipe(
        candidate: CommunityExpertRecipe,
        localName: ExpertLocalName
    ): SavedPointer {
        require(!candidate.animated)
        val local = checkNotNull(candidate.localSource) { "Review the locally generated image" }
        require(local.recipe == candidate.recipe)
        candidate.savedSource?.let { saved ->
            return verifySavedExpertSource(
                store,
                images,
                saved,
                candidate.recipe,
                local.previewBytes()
            )
        }
        return saveOwnExpertRaster(
            local.previewBytes(),
            PointerDesign(hotspotX = .5f, hotspotY = .5f),
            localName,
            candidate.recipe
        )
    }

    private suspend fun saveOwnExpertRaster(
        source: ByteArray,
        design: PointerDesign,
        localName: ExpertLocalName? = null,
        recipe: SpriteRecipeV2? = null
    ): SavedPointer = withContext(Dispatchers.IO + NonCancellable) {
        val normalized = images.normalizedPng(source)
        val id = UUID.nameUUIDFromBytes(
            "pointify-expert-own:".toByteArray() + normalized
        ).toString()
        var createdImage: String? = null
        var committed = false
        try {
            val snapshot = store.changeAndRead { current ->
                val existing = current.saved.firstOrNull { it.id == id }
                if (existing != null) {
                    val image = checkNotNull(existing.design.imageId)
                    check(
                        existing.design.copy(expertRecipe = null) ==
                            design.copy(imageId = image).validated()
                    )
                    check(images.exportBytes(image).contentEquals(normalized))
                    val name = localName?.forExisting(existing.name) ?: existing.name
                    val retained = existing.design.expertRecipe ?: recipe?.retain(image, normalized)
                    val next = existing.copy(
                        name = name,
                        design = existing.design.copy(expertRecipe = retained)
                    )
                    return@changeAndRead current.copy(
                        saved = current.saved.map { if (it.id == id) next else it }
                    )
                }
                val image = images.saveGeneratedBytes(source)
                createdImage = image
                current.saveProfile(
                    id,
                    localName?.forNew ?: expertPublicTitle("image/png"),
                    design.copy(imageId = image, expertRecipe = recipe?.retain(image, normalized))
                )
            }
            committed = true
            snapshot.saved.single { it.id == id }
        } finally {
            if (!committed) {
                createdImage?.let { image ->
                    removeUncommittedImage(store, images, image)
                }
            }
        }
    }

    override suspend fun openValidatedPreview(design: DownloadedDesign) {
        val candidate = withContext(Dispatchers.IO) {
            val native = design.payload.pointer.toNativePointer()
            val media = design.payload.expertMedia
            if (media != null) return@withContext expertPreview(design.title, native, media)
            val image = design.payload.imageCopy()?.let(images::normalizedPng)
            // Recheck transport bounds after native image decoding/normalization.
            CommunityDesignPayload(design.payload.pointer, image)
            NativeCommunityPreview(validateProfileName(design.title), native, image)
        }
        withContext(Dispatchers.Main) { showPreview(candidate) }
    }

    private fun expertPreview(
        title: String,
        native: PointerDesign,
        media: CommunityExpertMedia
    ): NativeCommunityPreview {
        val bytes = media.bytesCopy()
        val clip = media.validateExpertAsset(bytes)
        return NativeCommunityPreview(
            validateProfileName(title),
            native,
            bytes.takeIf {
                clip ==
                    null
            },
            clip,
            exactRaster = clip == null
        )
    }

    fun sourceRevision(profile: SavedPointer): String = reviewedSourceId(
        profile.id,
        ProfileFiles.encode(profile, images, includeExpertRecipe = false)
    )
}

private suspend fun verifySavedExpertSource(
    store: StudioStore,
    images: LocalImages,
    selected: SavedPointer,
    recipe: SpriteRecipeV2,
    raster: ByteArray
): SavedPointer = withContext(Dispatchers.IO) {
    val saved = requireNotNull(store.states.first().saved.singleOrNull { it == selected })
    val record = requireNotNull(saved.design.expertRecipe)
    require(saved.design.imageId == record.imageId)
    require(record.seed == recipe.seed && record.tokens == recipe.tokens().toList())
    require(record.matchesArchiveRaster(raster))
    require(images.exportBytes(record.imageId).contentEquals(raster))
    saved
}

/** Validate actual media; preserve the exact bytes and timing, never fall back on malformed data. */
private suspend fun removeUncommittedImage(store: StudioStore, images: LocalImages, image: String) {
    try {
        if (store.states.first().saved.none { it.design.imageId == image }) images.remove(image)
    } catch (_: java.io.IOException) {
        // Preserve the failure from saving the design.
    }
}

internal fun CommunityExpertMedia.validateExpertAsset(bytes: ByteArray): CursorGif.Clip? {
    if (mime == "image/gif") {
        return CursorGif.decode(bytes.inputStream()).also { gif ->
            require(gif.width == canvasWidth && gif.height == canvasHeight)
            require(gif.encodedFrameCount == frameCount && gif.encodedCycleMs == cycleMs)
            require(gif.exactTiming && gif.frames.all { frame -> frame.pixels.any { it == 0 } })
        }
    }
    require(ExpertRasterDraft.from(bytes) != null)
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(bounds.outWidth == canvasWidth && bounds.outHeight == canvasHeight)
    return null
}

private fun expertPublicTitle(mime: String) = if (mime ==
    "image/gif"
) {
    "Expert GIF"
} else {
    "Expert PNG"
}

private fun ExpertCommunityCandidate.asCommunityMedia() = CommunityExpertMedia(
    mime,
    canvasWidth,
    canvasHeight,
    design.hotspotX.toDouble(),
    design.hotspotY.toDouble(),
    frameCount,
    cycleMs,
    bytes()
)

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
