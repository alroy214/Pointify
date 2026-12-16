package com.alroy.pointify.designer

import androidx.compose.runtime.staticCompositionLocalOf
import com.alroy.pointify.core.PointerDesign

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
