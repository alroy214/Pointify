package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable

@Composable
internal fun studioAccountNavigation(
    navigation: StudioNavigationState,
    canNavigate: Boolean,
    accountBackup: @Composable () -> Unit = {}
) = StudioAccountNavigation(
    navigation,
    rememberStudioAccountEntry(studioCommunityAccountNeedsSignIn()),
    studioCommunityAccountAvailable(),
    canNavigate,
    accountBackup
)

internal enum class StudioAccountDestination { Closed, SignIn, Account }

@Composable
internal fun rememberStudioAccountEntry(needsSignIn: Boolean): StudioAccountEntry {
    val open = rememberSaveable { mutableStateOf(StudioAccountDestination.Closed) }
    val entry = StudioAccountEntry(open, needsSignIn)
    LaunchedEffect(needsSignIn, open.value) {
        when {
            !needsSignIn && open.value == StudioAccountDestination.SignIn ->
                open.value = StudioAccountDestination.Account
            needsSignIn && open.value == StudioAccountDestination.Account ->
                open.value = StudioAccountDestination.Closed
        }
    }
    return entry
}

internal class StudioAccountEntry(
    private val open: MutableState<StudioAccountDestination>,
    val needsSignIn: Boolean
) {
    val showsAccount: Boolean get() = !needsSignIn && open.value != StudioAccountDestination.Closed
    val showsSignIn: Boolean get() = needsSignIn && open.value == StudioAccountDestination.SignIn

    fun request() {
        open.value =
            if (needsSignIn) StudioAccountDestination.SignIn else StudioAccountDestination.Account
    }

    fun close() {
        open.value = StudioAccountDestination.Closed
    }
}

/** Keeps the previous screen mounted and restores its state on Back. */
internal class StudioAccountNavigation(
    private val navigation: StudioNavigationState,
    private val entry: StudioAccountEntry,
    private val available: Boolean,
    private val canNavigate: Boolean,
    private val accountBackup: @Composable () -> Unit = {}
) {
    val showing: Boolean get() = available && entry.showsAccount
    val avatar: (@Composable () -> Unit)? get() = if (available) accountAvatar else null
    val profile: (@Composable () -> Unit)? get() = if (available) homeProfile else null
    val content: (@Composable () -> Unit)? get() = if (showing) accountPage else null

    private val homeProfile: @Composable () -> Unit = {
        val nearProfile =
            navigation.scroll.scrollProgress > homeNavigationSections.indexOf(Screen.Settings) ||
                navigation.scroll.pendingSection == Screen.Account
        StudioCommunityHomeProfile(nearProfile, entry::request, ::openMyShapes)
    }

    private val accountPage: @Composable () -> Unit = {
        StudioCommunityAccountPage(close = ::close, openSettings = {
            expand(Screen.Settings)
        }, accountBackup = accountBackup, openMyShapes = ::openMyShapes)
    }

    @Composable
    fun LoginPopup() {
        if (available && entry.showsSignIn) StudioCommunityAccountLogin(entry::close)
    }

    private fun openMyShapes() {
        if (!available || !canNavigate) return
        close()
        navigation.expand(Screen.Community, DetailAnchor.MyCommunityShapes)
    }

    fun close() = entry.close()

    fun back() {
        if (showing) close() else navigation.back()
    }

    fun select(section: Screen) {
        val scrollToProfile = available && canNavigate && !entry.needsSignIn
        if (section == Screen.Account && scrollToProfile) {
            close()
            navigation.select(section)
        } else {
            switch(section, navigation::select)
        }
    }

    fun expand(section: Screen) = switch(section) { navigation.expand(it) }

    private fun switch(section: Screen, leave: (Screen) -> Unit) {
        if (section == Screen.Account) {
            if (available && canNavigate) entry.request()
        } else {
            close()
            leave(section)
        }
    }
}

private val accountAvatar: @Composable () -> Unit = { StudioCommunityAccountAvatar() }
