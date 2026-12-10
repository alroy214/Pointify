package com.alroy.pointify

import androidx.activity.compose.LocalActivity
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.community.CommunityAccountRoute
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.community.firebase.FirebasePreviewBackup
import com.alroy.pointify.community.firebase.FirebasePreviewBackupRevision
import com.alroy.pointify.community.firebase.VerifiedCommunityBackupIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

@Composable
internal fun PreviewCloudBackup(content: @Composable () -> Unit) {
    val activity = LocalActivity.current
    val context = LocalContext.current
    val config = remember(context) { loadPreviewCommunityConfig(context) }
    if (activity == null || config?.backupEnabled != true ||
        LocalCloudBackupGateway.current != null
    ) {
        content()
        return
    }
    var enabled by remember { mutableStateOf(false) }
    var host by remember { mutableStateOf<FirebaseCommunityHostSession?>(null) }
    val scope = rememberCoroutineScope()
    if (enabled) {
        DisposableEffect(activity, config) {
            val owner = runCatching {
                FirebaseCommunityHostSession(
                    activity,
                    config.firebase,
                    config.webClientId,
                    enableCloudBackup = true,
                    onSessionInvalidated = {}
                )
            }.getOrNull()
            host = owner
            onDispose { owner?.close() }
        }
    }
    val owner = host.takeIf { enabled }
    val gateway = remember(owner, scope) { owner?.backup?.let { PreviewBackupGateway(it, scope) } }
    DisposableEffect(gateway) { onDispose { gateway?.close() } }
    CompositionLocalProvider(LocalCloudBackupGateway provides gateway, content = content)
    OutlinedButton(onClick = {
        if (enabled) {
            host?.close()
            host = null
        }
        enabled = !enabled
    }) {
        Text(
            stringResource(
                if (enabled) R.string.cloud_backup_disconnect else R.string.cloud_backup_connect
            )
        )
    }
    if (owner != null) {
        CommunityAccountRoute(owner.account, owner.googleAvailable)
    } else if (enabled) {
        Text(stringResource(R.string.cloud_backup_failed))
    }
}

private class PreviewBackupGateway(
    private val remote: FirebasePreviewBackup,
    scope: CoroutineScope
) : CloudBackupGateway {
    private data class BoundSession(
        val ui: CloudBackupSession,
        val provider: VerifiedCommunityBackupIdentity
    )

    private data class Revision(val provider: FirebasePreviewBackupRevision) : CloudBackupRevision

    private val observerJob = SupervisorJob(scope.coroutineContext[Job])
    private val observerScope = CoroutineScope(scope.coroutineContext + observerJob)

    fun close() = observerJob.cancel()

    private val binding = remote.identity.map { it?.let { BoundSession(CloudBackupSession(), it) } }
        .stateIn(observerScope, SharingStarted.Eagerly, null)

    override val session = binding.map { it?.ui }
        .stateIn(observerScope, SharingStarted.Eagerly, null)

    private fun verified(candidate: CloudBackupSession) = binding.value?.takeIf {
        observerJob.isActive && it.ui === candidate && remote.isCurrent(it.provider)
    }?.provider

    override fun isCurrent(session: CloudBackupSession): Boolean = verified(session) != null

    override suspend fun review(session: CloudBackupSession): CloudBackupSnapshot? =
        remote.review(checkNotNull(verified(session)))?.let {
            CloudBackupSnapshot(Revision(it.revision), it.bytes)
        }

    override suspend fun save(
        session: CloudBackupSession,
        expectedRevision: CloudBackupRevision?,
        bytes: ByteArray
    ) {
        remote.save(
            checkNotNull(verified(session)),
            expectedRevision?.let {
                (it as Revision).provider
            },
            bytes
        )
    }

    override suspend fun delete(
        session: CloudBackupSession,
        expectedRevision: CloudBackupRevision
    ) {
        remote.delete(checkNotNull(verified(session)), (expectedRevision as Revision).provider)
    }
}
