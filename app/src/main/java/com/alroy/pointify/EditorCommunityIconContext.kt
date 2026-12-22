package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerImageSource
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.source

internal data class EditorCommunityIconContext(
    val label: Int? = null,
    val publish: (() -> Unit)? = null,
    val exactAction: StudioEditorCommunityState? = null
)

internal val LocalEditorCommunityIconContext = compositionLocalOf { EditorCommunityIconContext() }
internal fun studioStatusHistory(
    profile: SavedPointer?,
    expertReceipt: Boolean,
    community: EditorCommunityIconContext,
    editor: StudioEditorState,
    idle: Boolean,
    images: LocalImages
): @Composable () -> Unit = {
    val imported = images.source(profile?.design?.imageId) == PointerImageSource.Imported
    StudioEditorHistory(
        profile,
        expertReceipt,
        editor,
        idle,
        community,
        savedImported = imported
    )
}
