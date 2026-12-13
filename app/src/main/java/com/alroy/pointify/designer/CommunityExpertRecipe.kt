package com.alroy.pointify.designer

import androidx.compose.runtime.staticCompositionLocalOf

/** Only immutable numeric generation inputs cross the in-memory screen boundary. */
internal data class CommunityExpertRecipe(val recipe: SpriteRecipeV2, val animated: Boolean)

internal val LocalStageCommunityExpertRecipe =
    staticCompositionLocalOf<((CommunityExpertRecipe) -> Unit)?> { null }

internal val LocalOpenCommunityForExpert = staticCompositionLocalOf<(() -> Unit)?> { null }
