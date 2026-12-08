package com.alroy.pointify

import androidx.compose.runtime.Composable
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.StudioStore

internal val communityEntry: (@Composable (StudioStore, LocalImages) -> Unit)? = null

internal val communityPage: (@Composable (StudioStore, LocalImages, () -> Unit) -> Unit)? = null
