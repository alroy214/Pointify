package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import com.alroy.pointify.core.SavedPointer

internal val LocalPublishedLibraryResolver =
    compositionLocalOf<(@Composable (List<SavedPointer>) -> Map<String, Int>)?> { null }

internal val LocalPublishedLibraryLabels = compositionLocalOf<Map<String, Int>> { emptyMap() }

internal val LocalRetryStudioPublication =
    compositionLocalOf<((SavedPointer) -> (() -> Unit)?)?> { null }

internal val LocalStudioExpertReceipt =
    compositionLocalOf<(@Composable (SavedPointer) -> Boolean)?> { null }

internal val LocalStudioCommunityStatus =
    compositionLocalOf<(@Composable (SavedPointer, Boolean) -> Unit)?> { null }

internal data class StudioEditorCommunityState(
    val label: Int,
    val allowNew: Boolean = false,
    val action: (() -> Unit)? = null,
    val actionLabel: Int? = null,
    val secondaryAction: (() -> Unit)? = null,
    val secondaryActionLabel: Int? = null
)

internal val LocalStudioEditorCommunityState =
    compositionLocalOf<
        (
            @Composable (
                SavedPointer,
                Boolean
            ) -> StudioEditorCommunityState?
        )?
        > { null }
