package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.StateFlow

/** A new identity object is required on sign-out, account switch, or host disposal. */
internal class CloudBackupSession

/** Captured server revision plus timestamp; only its originating gateway may consume it. */
internal interface CloudBackupRevision

internal data class CloudBackupSnapshot(val revision: CloudBackupRevision, val bytes: ByteArray)

/** Optional, explicit provider. The null default does not initialize auth or a network client. */
internal val LocalCloudBackupGateway = staticCompositionLocalOf<CloudBackupGateway?> { null }

internal interface CloudBackupGateway {
    val session: StateFlow<CloudBackupSession?>

    fun isCurrent(session: CloudBackupSession): Boolean = this.session.value === session

    /** Optional owner-incarnation capability; never inferred from the device or backup payload. */
    fun privateCursorBinding(session: CloudBackupSession): PrivateCursorRemoteInventory? = null

    suspend fun review(session: CloudBackupSession): CloudBackupSnapshot?

    /** null means the reviewed server slot was empty, not an unconditional write. */
    suspend fun save(
        session: CloudBackupSession,
        expectedRevision: CloudBackupRevision?,
        bytes: ByteArray
    )

    suspend fun delete(session: CloudBackupSession, expectedRevision: CloudBackupRevision)
}

internal interface NamedCursorCloudGateway {
    /** Explicit, one-shot verified Preview enrollment. No server or token values reach the UI. */
    suspend fun enrollNamedProfiles(session: CloudBackupSession): Boolean = false

    suspend fun reviewNamedProfiles(session: CloudBackupSession): CloudBackupSnapshot?
    suspend fun saveNamedProfiles(
        session: CloudBackupSession,
        expectedRevision: CloudBackupRevision?,
        bytes: ByteArray,
        stillSelected: () -> Boolean
    )
}

internal val LocalNamedCursorCloudGateway =
    staticCompositionLocalOf<NamedCursorCloudGateway?> { null }

internal const val MAX_CLOUD_BACKUP_BYTES = 768 * 1024

internal class CloudBackupTooLargeException : IllegalArgumentException()

internal data class BackupAccountAccess(
    val verified: Boolean,
    val action: (@Composable () -> Unit)?
)

internal val LocalBackupAccountAccess = staticCompositionLocalOf<BackupAccountAccess?> { null }

internal class AccountBackupFeedback {
    var message by mutableStateOf<Int?>(null)
}
