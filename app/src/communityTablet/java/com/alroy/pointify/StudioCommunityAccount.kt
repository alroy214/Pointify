package com.alroy.pointify

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.community.CommunityAccountDestination
import com.alroy.pointify.community.CommunityAccountDialog
import com.alroy.pointify.community.CommunityAccountStatus
import com.alroy.pointify.community.CommunityNavigationAvatar

@Composable
internal fun studioCommunityAccountAvailable(): Boolean = LocalNativeCommunityHost.current != null

@Composable
internal fun studioCommunityAccountNeedsSignIn(): Boolean {
    val account = LocalNativeCommunityHost.current?.owner?.account ?: return false
    return account.state.collectAsState().value.status == CommunityAccountStatus.SIGNED_OUT
}

@Composable
internal fun StudioCommunityAccountLogin(close: () -> Unit) {
    val owner = LocalNativeCommunityHost.current?.owner ?: return
    CommunityAccountDialog(owner.account, owner.googleAvailable, close)
}

@Composable
internal fun StudioCommunityAccountAvatar() {
    CommunityNavigationAvatar(
        LocalNativeCommunityHost.current?.controllers?.profile,
        preview = { design, modifier -> CommunityCatalogPreview(design, modifier) },
        modifier = Modifier.size(26.dp)
    )
}

@Composable
internal fun StudioCommunityAccountPage(close: () -> Unit, openSettings: () -> Unit) {
    val state = LocalNativeCommunityHost.current
    val owner = state?.owner
    if (state == null || owner == null) {
        BackHandler(onBack = close)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.community_host_unavailable))
        }
    } else if (owner.deletionInProcess.collectAsState().value) {
        BackHandler(onBack = close)
        NativePendingDeletionPanel(owner, close)
    } else {
        CommunityAccountDestination(
            owner.account,
            owner.googleAvailable,
            state.controllers,
            preview = { design, modifier -> CommunityCatalogPreview(design, modifier) },
            close = close,
            settingsLabel = stringResource(R.string.ui_settings),
            onSettings = openSettings,
            privacy = owner.accountVisibility.collectAsState().value
        )
    }
}
