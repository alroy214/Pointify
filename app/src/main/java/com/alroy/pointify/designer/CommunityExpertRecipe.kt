package com.alroy.pointify.designer

import androidx.compose.runtime.staticCompositionLocalOf
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.matchesArchiveRaster

/** Local source is held only in memory; the remote request still contains numeric recipe inputs. */
internal data class CommunityExpertRecipe(
    val recipe: SpriteRecipeV2,
    val animated: Boolean,
    val localSource: ExpertRasterDraft? = null,
    val publishRequested: Boolean = false,
    val savedSource: SavedPointer? = null
)

internal data class ExpertEditorPublication(
    val design: PointerDesign,
    val candidate: CommunityExpertRecipe
)

/** Restore only exact recipe-backed local art; canonical server review still proves the render. */
internal fun rehydrateSavedExpertPublication(
    profile: SavedPointer,
    images: LocalImages
): ExpertEditorPublication? {
    val record = profile.design.expertRecipe ?: return null
    if (profile.design.imageId != record.imageId) return null
    return runCatching {
        val raster = images.exportBytes(record.imageId)
        require(record.matchesArchiveRaster(raster))
        val prompt = (record.tokens + listOf(2L) + List(11) { 0L }).toLongArray()
        val recipe = SpriteRecipeV2.capture(record.seed, prompt)
        val draft = requireNotNull(
            ExpertRasterDraft.fromRender(ExpertRecipeRender(recipe, raster))
        )
        ExpertEditorPublication(
            profile.design,
            CommunityExpertRecipe(recipe, false, draft, savedSource = profile)
        )
    }.getOrNull()
}

internal val LocalRememberExpertEditorPublication =
    staticCompositionLocalOf<((ExpertEditorPublication) -> Unit)?> { null }

internal val LocalStageCommunityExpertRecipe =
    staticCompositionLocalOf<((CommunityExpertRecipe) -> Unit)?> { null }

internal val LocalOpenCommunityForExpert = staticCompositionLocalOf<(() -> Unit)?> { null }

internal data class ExpertDraftPublicationUi(
    val label: Int,
    val profile: SavedPointer? = null,
    val working: Boolean = false,
    val published: Boolean = false,
    val canRetry: Boolean = false,
    val retry: (() -> Unit)? = null
)

internal val LocalExpertDraftPublication =
    staticCompositionLocalOf<((ExpertRasterDraft) -> ExpertDraftPublicationUi?)?> { null }

internal val LocalAdoptSavedExpertDesign =
    staticCompositionLocalOf<((SavedPointer) -> Boolean)?> { null }

internal fun adopt(save: (SavedPointer) -> Boolean, clear: () -> Unit) = { saved: SavedPointer ->
    save(saved).also { adopted -> if (adopted) clear() }
}
