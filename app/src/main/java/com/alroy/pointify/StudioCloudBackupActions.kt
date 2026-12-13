package com.alroy.pointify

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alroy.pointify.core.StudioBackupArchive
import com.alroy.pointify.core.StudioBackupOperations
import com.alroy.pointify.core.StudioState

@Composable
internal fun StudioCloudBackupActions(
    gateway: CloudBackupGateway,
    executor: BackupActionRunner,
    canStart: () -> Boolean,
    operations: StudioBackupOperations,
    state: () -> StudioState,
    feedback: AccountBackupFeedback
) {
    val session by gateway.session.collectAsStateWithLifecycle()
    val identity = session
    LaunchedEffect(gateway, identity) { feedback.message = null }
    if (identity == null) {
        val access = LocalBackupAccountAccess.current
        Text(
            stringResource(
                if (access?.verified == true) {
                    R.string.backup_account_unavailable
                } else {
                    R.string.cloud_backup_needs_account
                }
            )
        )
        access?.action?.invoke()
        return
    }
    var optedIn by remember(gateway, identity) { mutableStateOf(false) }
    Text(
        stringResource(R.string.cloud_backup_description),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    if (!optedIn) {
        OutlinedButton(enabled = canStart(), onClick = { optedIn = true }) {
            Text(stringResource(R.string.cloud_backup_opt_in))
        }
        return
    }
    val ui = remember(gateway, identity) { CloudBackupUi() }
    val commands = CloudBackupCommands(gateway, identity, ui, executor, operations, state)
    CloudBackupEditor(commands, ui, canStart, feedback.message) {
        feedback.message = null
        optedIn = false
    }
}

private data class PendingCloudBackupAction(
    val action: CloudBackupAction,
    val reviewed: CloudBackupSnapshot?
)

private class CloudBackupUi {
    var confirmation by mutableStateOf<PendingCloudBackupAction?>(null)
    var restore by mutableStateOf<StudioBackupArchive?>(null)
    var knownExists by mutableStateOf<Boolean?>(null)
    var message by mutableStateOf<Int?>(null)
}

private enum class CloudBackupAction { Save, Delete }

private class CloudBackupCommands(
    private val gateway: CloudBackupGateway,
    private val identity: CloudBackupSession,
    private val ui: CloudBackupUi,
    private val executor: BackupActionRunner,
    private val operations: StudioBackupOperations,
    private val state: () -> StudioState
) {
    fun active() = gateway.isCurrent(identity)

    fun beginSave() = reviewRemote {
        ui.confirmation = PendingCloudBackupAction(CloudBackupAction.Save, it)
    }

    fun beginRestore() = reviewRemote { remote ->
        if (remote != null) {
            val validated = operations.inspectAccount(remote.bytes)
            requireActive()
            ui.restore = validated
        }
    }

    fun beginDelete() = reviewRemote { remote ->
        if (remote != null) {
            ui.confirmation = PendingCloudBackupAction(CloudBackupAction.Delete, remote)
        }
    }

    private fun reviewRemote(next: suspend (CloudBackupSnapshot?) -> Unit) =
        executor.run(R.string.cloud_backup_failed) {
            ui.message = null
            ui.knownExists = null
            requireActive()
            val remote = gateway.review(identity)
            requireActive()
            ui.knownExists = remote != null
            next(remote)
        }

    fun commitRestore(archive: StudioBackupArchive, appearance: Boolean) =
        executor.run(R.string.backup_restore_failed) {
            ui.restore = null
            requireActive()
            operations.restore(archive, appearance, authorized = ::active) { }
            showIfActive(R.string.backup_restored)
        }

    fun change(confirmed: PendingCloudBackupAction) = executor.run(R.string.cloud_backup_failed) {
        requireActive()
        ui.message = null
        ui.knownExists = null
        if (confirmed.action == CloudBackupAction.Save) {
            save(confirmed.reviewed?.revision)
        } else {
            gateway.delete(identity, checkNotNull(confirmed.reviewed).revision)
            if (active()) ui.knownExists = false
            showIfActive(R.string.cloud_backup_deleted)
        }
    }

    private suspend fun save(revision: CloudBackupRevision?) {
        try {
            val bytes = operations.exportForAccount(state())
            requireActive()
            gateway.save(identity, revision, bytes)
            if (active()) ui.knownExists = true
            showIfActive(R.string.cloud_backup_saved)
        } catch (_: CloudBackupTooLargeException) {
            showIfActive(R.string.cloud_backup_too_large)
        }
    }

    private fun showIfActive(message: Int) {
        if (active()) ui.message = message
    }

    private fun requireActive() = check(active()) { "Backup account changed" }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloudBackupEditor(
    commands: CloudBackupCommands,
    ui: CloudBackupUi,
    canStart: () -> Boolean,
    error: Int?,
    onDisconnect: () -> Unit
) {
    val enabled = canStart() && commands.active()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(
            enabled = enabled,
            onClick = commands::beginSave,
            modifier = Modifier.testTag("account-backup-save")
        ) {
            Text(stringResource(R.string.backup_action_save))
        }
        OutlinedButton(
            enabled = enabled,
            onClick = commands::beginRestore,
            modifier = Modifier.testTag("account-backup-restore")
        ) {
            Text(stringResource(R.string.backup_action_restore))
        }
    }
    val status = ui.knownExists?.let {
        if (it) R.string.backup_account_copy_available else R.string.backup_account_no_copy
    }
    BackupResultStatus(error ?: ui.message ?: status)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (ui.knownExists == true) {
            TextButton(enabled = enabled, onClick = commands::beginDelete) {
                Text(stringResource(R.string.cloud_backup_delete))
            }
        }
        TextButton(enabled = enabled, onClick = onDisconnect) {
            Text(stringResource(R.string.backup_account_disconnect_here))
        }
    }
    ui.confirmation?.let { pending ->
        CloudBackupConfirm(
            pending.action,
            pending.reviewed != null,
            enabled,
            dismiss = { ui.confirmation = null }
        ) {
            ui.confirmation = null
            commands.change(pending)
        }
    }
    ui.restore?.let { archive ->
        BackupRestoreReview(
            archive.metadata.saved.size,
            enabled = enabled,
            dismiss = { ui.restore = null },
            restore = { appearance -> commands.commitRestore(archive, appearance) }
        )
    }
}

@Composable
private fun CloudBackupConfirm(
    action: CloudBackupAction,
    exists: Boolean,
    enabled: Boolean,
    dismiss: () -> Unit,
    confirm: () -> Unit
) {
    val title = when {
        action == CloudBackupAction.Delete -> R.string.cloud_backup_delete
        exists -> R.string.cloud_backup_replace
        else -> R.string.cloud_backup_save
    }
    val details = when {
        action == CloudBackupAction.Delete -> R.string.cloud_backup_delete_confirmation
        exists -> R.string.cloud_backup_replace_confirmation
        else -> R.string.cloud_backup_save_confirmation
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(details)) },
        confirmButton = {
            TextButton(enabled = enabled, onClick = confirm) { Text(stringResource(title)) }
        },
        dismissButton = {
            TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}
