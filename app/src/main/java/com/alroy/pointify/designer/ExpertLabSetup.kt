package com.alroy.pointify.designer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

internal data class ExpertLabSetup(val ready: Boolean, val content: @Composable () -> Unit)

internal val LocalExpertLabSetup = staticCompositionLocalOf<ExpertLabSetup?> { null }
