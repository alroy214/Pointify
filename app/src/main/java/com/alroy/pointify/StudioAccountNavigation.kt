package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable

@Composable
internal fun studioAccountNavigation(navigation: StudioNavigationState, canNavigate: Boolean) =
    StudioAccountNavigation(
        navigation,
        rememberSaveable { mutableStateOf(false) },
        studioCommunityAccountAvailable(),
        canNavigate
    )

/** Keeps the previous screen mounted and restores its state on Back. */
internal class StudioAccountNavigation(
    private val navigation: StudioNavigationState,
    private val open: MutableState<Boolean>,
    private val available: Boolean,
    private val canNavigate: Boolean
) {
    val showing: Boolean get() = available && open.value
    val avatar: (@Composable () -> Unit)? get() = if (available) accountAvatar else null
    val content: (@Composable () -> Unit)? get() = if (showing) accountPage else null

    private val accountPage: @Composable () -> Unit = {
        StudioCommunityAccountPage(close = ::close, openSettings = { expand(Screen.Settings) })
    }

    fun close() {
        open.value = false
    }

    fun back() {
        if (showing) close() else navigation.back()
    }

    fun select(section: Screen) = switch(section, navigation::select)

    fun expand(section: Screen) = switch(section) { navigation.expand(it) }

    private fun switch(section: Screen, leave: (Screen) -> Unit) {
        if (section == Screen.Account) {
            if (available && canNavigate) open.value = true
        } else {
            close()
            leave(section)
        }
    }
}

private val accountAvatar: @Composable () -> Unit = { StudioCommunityAccountAvatar() }
