package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import com.alroy.pointify.core.SavedPointer

internal val LocalPublishedLibraryResolver =
    compositionLocalOf<(@Composable (List<SavedPointer>) -> Map<String, Int>)?> { null }

internal val LocalPublishedLibraryLabels = compositionLocalOf<Map<String, Int>> { emptyMap() }

internal val LocalRetryStudioPublication =
    compositionLocalOf<((SavedPointer) -> (() -> Unit)?)?> { null }

internal val LocalStudioCommunityStatus =
    compositionLocalOf<(@Composable (SavedPointer?) -> Unit)?> { null }
