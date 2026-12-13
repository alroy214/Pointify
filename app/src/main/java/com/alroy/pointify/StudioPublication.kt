package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.alroy.pointify.core.SavedPointer

/** One saved design handoff; navigation is not consent to publish it. */
internal class StudioPublication(
    private val canStage: () -> Boolean,
    private val open: () -> Boolean
) {
    var design by mutableStateOf<SavedPointer?>(null)
        private set

    fun clear() {
        design = null
    }

    fun publisher(available: Boolean): ((SavedPointer) -> Unit)? =
        if (available) ::publish else null

    private fun publish(profile: SavedPointer) {
        if (profile.canPublishFromStudio && canStage() && open()) design = profile
    }
}

@Composable
internal fun rememberStudioPublication(
    available: Boolean,
    page: Screen,
    canStage: () -> Boolean,
    open: () -> Boolean
): StudioPublication {
    val currentCanStage by rememberUpdatedState(canStage)
    val currentOpen by rememberUpdatedState(open)
    val currentAvailable by rememberUpdatedState(available)
    val publication = remember {
        StudioPublication({ currentAvailable && currentCanStage() }, { currentOpen() })
    }
    LaunchedEffect(page) {
        if (page != Screen.Community) publication.clear()
    }
    return publication
}
