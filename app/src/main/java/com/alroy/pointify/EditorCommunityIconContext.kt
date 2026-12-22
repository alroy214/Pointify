package com.alroy.pointify

import androidx.compose.runtime.compositionLocalOf

internal data class EditorCommunityIconContext(
    val label: Int? = null,
    val publish: (() -> Unit)? = null,
    val exactAction: StudioEditorCommunityState? = null
)

internal val LocalEditorCommunityIconContext = compositionLocalOf { EditorCommunityIconContext() }
