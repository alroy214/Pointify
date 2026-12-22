package com.alroy.pointify.designer

import androidx.compose.runtime.staticCompositionLocalOf
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer

/** Local source is held only in memory; the remote request still contains numeric recipe inputs. */
internal data class CommunityExpertRecipe(
    val recipe: SpriteRecipeV2,
    val animated: Boolean,
    val localSource: ExpertRasterDraft? = null,
    val publishRequested: Boolean = false
)

internal data class ExpertEditorPublication(
    val design: PointerDesign,
    val candidate: CommunityExpertRecipe
)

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
