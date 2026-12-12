package com.alroy.pointify.designer

import androidx.compose.runtime.staticCompositionLocalOf

/** Mounted only by the private Expert lab; null trial still permits local preview. */
internal data class ExpertGifActions(val trial: (suspend (ExpertGifPreview) -> Boolean)?)

internal val LocalExpertGifActions = staticCompositionLocalOf<ExpertGifActions?> { null }
