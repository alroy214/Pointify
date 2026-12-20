package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.alroy.pointify.community.CommunityAccountEntry
import com.alroy.pointify.community.CommunityAccountStatus
import com.alroy.pointify.community.firebase.FirebaseBackupRevisionConflict
import com.alroy.pointify.community.firebase.FirebaseCommunityHostSession
import com.alroy.pointify.community.firebase.FirebasePreviewBackup
import com.alroy.pointify.community.firebase.FirebasePreviewBackupRevision
import com.alroy.pointify.community.firebase.VerifiedCommunityBackupIdentity
import com.alroy.pointify.core.recoverOperation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

@Composable
internal fun PreviewCloudBackup(content: @Composable () -> Unit) {
    if (LocalCloudBackupGateway.current != null) {
        content()
        return
    }
    val owner = LocalNativeCommunityHost.current?.owner
    val context = LocalContext.current.applicationContext
    val namedEnabled =
        remember(context) {
            loadPreviewCommunityConfig(context)?.namedCursorProfilesEnabled ==
                true
        }
    val scope = rememberCoroutineScope()
    val gateway = remember(owner, scope) { owner?.backup?.let { PreviewBackupGateway(it, scope) } }
    DisposableEffect(gateway) { onDispose { gateway?.close() } }
    val status = owner?.account?.state?.collectAsState()?.value?.status
    val access = if (owner != null && owner.backup != null && status != null) {
        backupAccess(owner, status)
    } else {
        null
    }
    CompositionLocalProvider(
        LocalCloudBackupGateway provides gateway,
        LocalNamedCursorCloudGateway provides gateway?.takeIf { namedEnabled },
        LocalBackupAccountAccess provides access,
        content = content
    )
}

private fun backupAccess(
    owner: FirebaseCommunityHostSession,
    status: CommunityAccountStatus
): BackupAccountAccess {
    if (status == CommunityAccountStatus.VERIFIED) return BackupAccountAccess(true, null)
    val label = if (status == CommunityAccountStatus.UNVERIFIED) {
        R.string.backup_account_verify
    } else {
        R.string.backup_account_sign_in
    }
    return BackupAccountAccess(false) {
        CommunityAccountEntry(owner.account, owner.googleAvailable, labelOverride = label)
    }
}

private class PreviewBackupGateway(
    private val remote: FirebasePreviewBackup,
    scope: CoroutineScope
) : CloudBackupGateway,
    NamedCursorCloudGateway {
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

    override fun privateCursorBinding(session: CloudBackupSession): PrivateCursorRemoteInventory? =
        verified(session)?.let(remote::accountIncarnation)?.takeIf { isCurrent(session) }?.let {
            PrivateCursorRemoteInventory(PrivateCursorAccount(it.uid, it.createdAtMillis), session)
        }

    override suspend fun review(session: CloudBackupSession): CloudBackupSnapshot? =
        remote.review(checkNotNull(verified(session)))?.let {
            CloudBackupSnapshot(Revision(it.revision), it.bytes)
        }

    override suspend fun enrollNamedProfiles(session: CloudBackupSession): Boolean =
        verified(session)?.let { remote.enrollNamedProfiles(it) } == true

    override suspend fun reviewNamedProfiles(session: CloudBackupSession): CloudBackupSnapshot? =
        remote.reviewNamedProfiles(checkNotNull(verified(session)))?.let {
            CloudBackupSnapshot(Revision(it.revision), it.bytes)
        }

    override suspend fun saveNamedProfiles(
        session: CloudBackupSession,
        expectedRevision: CloudBackupRevision?,
        bytes: ByteArray,
        stillSelected: () -> Boolean
    ) {
        recoverOperation(onFailure = { throw namedSyncError(it) }) {
            remote.saveNamedProfiles(
                checkNotNull(verified(session)),
                expectedRevision?.let { (it as Revision).provider },
                bytes,
                stillSelected
            )
        }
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

private fun namedSyncError(error: Exception): Exception = if (generateSequence<Throwable>(error) {
        it.cause
    }.take(MAX_CONFLICT_CAUSE_DEPTH).any { it is FirebaseBackupRevisionConflict }
) {
    NamedCursorRevisionConflict(error)
} else {
    error
}

private const val MAX_CONFLICT_CAUSE_DEPTH = 8
