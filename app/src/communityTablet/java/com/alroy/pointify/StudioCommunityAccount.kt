package com.alroy.pointify

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alroy.pointify.community.CommunityAccountDestination
import com.alroy.pointify.community.CommunityAccountDialog
import com.alroy.pointify.community.CommunityAccountStatus
import com.alroy.pointify.community.CommunityNavigationAvatar
import com.alroy.pointify.community.LocalCommunityModerationDialogsEnabled
import com.alroy.pointify.community.R as CommunityR

@Composable
internal fun StudioBackgroundCommunityContent(visible: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalCommunityModerationDialogsEnabled provides visible,
        content = content
    )
}

@Composable
internal fun studioCommunityAccountAvailable(): Boolean = LocalNativeCommunityHost.current != null

@Composable
internal fun studioCommunityAccountNeedsSignIn(): Boolean {
    val account = LocalNativeCommunityHost.current?.owner?.account ?: return false
    return account.state.collectAsStateWithLifecycle().value.status ==
        CommunityAccountStatus.SIGNED_OUT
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
internal fun StudioCommunityAccountPage(
    close: () -> Unit,
    openSettings: () -> Unit,
    accountBackup: @Composable () -> Unit,
    openMyShapes: () -> Unit
) {
    val state = LocalNativeCommunityHost.current
    val owner = state?.owner
    if (state == null || owner == null) {
        BackHandler(onBack = close)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.community_host_unavailable))
        }
    } else if (owner.deletionInProcess.collectAsStateWithLifecycle().value) {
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
            privacy = owner.accountVisibility.collectAsStateWithLifecycle().value,
            retryProfile = state::openGallery,
            expandableDesigns = true,
            accountBackup = accountBackup,
            onDiscoverMyShapes = openMyShapes.takeIf {
                state.controllers?.gallery?.canBrowseOwnDesigns == true &&
                    owner.expertSubmissionOwner() != null
            }
        )
    }
}

@Composable
internal fun StudioCommunityHomeProfile(
    nearProfile: Boolean,
    openAccount: () -> Unit,
    openMyShapes: () -> Unit
) {
    val host = LocalNativeCommunityHost.current
    val owner = host?.owner
    val status = owner?.account?.state?.collectAsStateWithLifecycle()?.value?.status
    var opened by remember(owner, status) { mutableStateOf(false) }
    LaunchedEffect(nearProfile, owner, status) {
        if (nearProfile) opened = true
    }
    val deleting = owner?.deletionInProcess?.collectAsStateWithLifecycle()?.value == true
    val showProfile = opened && status != CommunityAccountStatus.SIGNED_OUT && !deleting
    if (host != null && owner != null && showProfile) {
        Box(
            Modifier.fillMaxWidth()
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f),
                    MaterialTheme.shapes.extraLarge
                )
                .padding(12.dp)
        ) {
            CommunityAccountDestination(
                owner.account,
                owner.googleAvailable,
                host.controllers,
                preview = { design, modifier -> CommunityCatalogPreview(design, modifier) },
                close = {},
                settingsLabel = null,
                onSettings = {},
                privacy = owner.accountVisibility.collectAsStateWithLifecycle().value,
                embedded = true,
                retryProfile = host::openGallery,
                onDiscoverMyShapes = openMyShapes.takeIf {
                    host.controllers?.gallery?.canBrowseOwnDesigns == true &&
                        owner.expertSubmissionOwner() != null
                }
            )
        }
    } else {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                stringResource(R.string.community_nav_you),
                style = MaterialTheme.typography.titleLarge
            )
            OutlinedButton(onClick = openAccount, enabled = owner != null) {
                Text(
                    stringResource(
                        if (status == CommunityAccountStatus.SIGNED_OUT) {
                            CommunityR.string.community_sign_in
                        } else {
                            CommunityR.string.community_my_profile
                        }
                    )
                )
            }
        }
    }
}
