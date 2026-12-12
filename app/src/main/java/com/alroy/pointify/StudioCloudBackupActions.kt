package com.alroy.pointify

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alroy.pointify.core.StudioBackupArchive
import com.alroy.pointify.core.StudioBackupOperations
import com.alroy.pointify.core.StudioState

private data class AccountReview(val snapshot: CloudBackupSnapshot?)

@Composable
internal fun StudioCloudBackupActions(
    gateway: CloudBackupGateway,
    executor: BackupActionRunner,
    canStart: () -> Boolean,
    operations: StudioBackupOperations,
    state: () -> StudioState
) {
    val session by gateway.session.collectAsStateWithLifecycle()
    val identity = session
    if (identity == null) {
        Text(stringResource(R.string.cloud_backup_needs_account))
        return
    }
    var optedIn by remember(gateway, identity) { mutableStateOf(false) }
    if (!optedIn) {
        OutlinedButton(enabled = canStart(), onClick = { optedIn = true }) {
            Text(stringResource(R.string.cloud_backup_opt_in))
        }
        return
    }
    val ui = remember(gateway, identity) { CloudBackupUi() }
    val commands = CloudBackupCommands(gateway, identity, ui, executor, operations, state)
    CloudBackupEditor(commands, ui, canStart)
}

private class CloudBackupUi {
    var review by mutableStateOf<AccountReview?>(null)
    var restore by mutableStateOf<StudioBackupArchive?>(null)
    var action by mutableStateOf<CloudBackupAction?>(null)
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

    fun checkRemote() = executor.run(R.string.cloud_backup_failed) {
        ui.message = null
        ui.review = null
        val remote = gateway.review(identity)
        requireActive()
        ui.review = AccountReview(remote)
    }

    fun reviewRestore(remote: CloudBackupSnapshot) = executor.run(R.string.backup_invalid_file) {
        requireActive()
        val validated = operations.inspectAccount(remote.bytes)
        requireActive()
        ui.restore = validated
    }

    fun commitRestore(archive: StudioBackupArchive, appearance: Boolean) =
        executor.run(R.string.backup_restore_failed) {
            ui.restore = null
            requireActive()
            operations.restore(archive, appearance, authorized = ::active) { }
            showIfActive(R.string.backup_restored)
        }

    fun change(action: CloudBackupAction, remote: CloudBackupSnapshot?) =
        executor.run(R.string.cloud_backup_failed) {
            requireActive()
            ui.review = null
            ui.message = null
            if (action == CloudBackupAction.Save) {
                save(remote?.revision)
            } else {
                gateway.delete(identity, checkNotNull(remote).revision)
                showIfActive(R.string.cloud_backup_deleted)
            }
        }

    private suspend fun save(revision: CloudBackupRevision?) {
        try {
            val bytes = operations.exportForAccount(state())
            requireActive()
            gateway.save(identity, revision, bytes)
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

@Composable
private fun CloudBackupEditor(
    commands: CloudBackupCommands,
    ui: CloudBackupUi,
    canStart: () -> Boolean
) {
    val enabled = canStart() && commands.active()
    Text(stringResource(R.string.cloud_backup_description))
    OutlinedButton(enabled = enabled, onClick = commands::checkRemote) {
        Text(stringResource(R.string.cloud_backup_check))
    }
    ui.review?.let { reviewed ->
        val remote = reviewed.snapshot
        CloudBackupReviewButtons(
            remote != null,
            enabled,
            save = { ui.action = CloudBackupAction.Save },
            delete = { ui.action = CloudBackupAction.Delete },
            restore = { remote?.let(commands::reviewRestore) }
        )
        ui.action?.let { action ->
            CloudBackupConfirm(action, remote != null, enabled, dismiss = { ui.action = null }) {
                ui.action = null
                commands.change(action, remote)
            }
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
    ui.message?.let { Text(stringResource(it)) }
}

@Composable
private fun CloudBackupReviewButtons(
    hasBackup: Boolean,
    enabled: Boolean,
    save: () -> Unit,
    delete: () -> Unit,
    restore: () -> Unit
) {
    OutlinedButton(enabled = enabled, onClick = save) {
        Text(
            stringResource(
                if (hasBackup) R.string.cloud_backup_replace else R.string.cloud_backup_save
            )
        )
    }
    if (hasBackup) {
        OutlinedButton(enabled = enabled, onClick = restore) {
            Text(stringResource(R.string.cloud_backup_review))
        }
        OutlinedButton(enabled = enabled, onClick = delete) {
            Text(stringResource(R.string.cloud_backup_delete))
        }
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
