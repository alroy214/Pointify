package com.alroy.pointify.designer

import androidx.compose.runtime.staticCompositionLocalOf

internal fun interface ExpertRecipeQueueAction {
    suspend fun submit(recipe: SpriteRecipeV2, animated: Boolean): Int
}

internal val LocalExpertRecipeQueue = staticCompositionLocalOf<ExpertRecipeQueueAction?> { null }
