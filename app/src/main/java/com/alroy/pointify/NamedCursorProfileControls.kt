package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.StudioBackupOperations
import com.alroy.pointify.core.recoverOperation
import com.alroy.pointify.core.validateProfileName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun NamedCursorProfileControls(
    sync: NamedCursorSync,
    operations: StudioBackupOperations,
    executor: BackupActionRunner,
    canStart: () -> Boolean,
    feedback: AccountBackupFeedback
) {
    val profiles = sync.profiles
    val active = profiles?.singleOrNull { it.id == sync.selected }
    var choosing by remember(sync) { mutableStateOf(false) }
    var creating by remember(sync) { mutableStateOf(false) }
    val enabled = canStart() && sync.active()
    val clearLegacy = LocalClearDefaultCursorRestore.current
    NamedCursorQueueStatus(sync)
    if (active != null) Text(stringResource(R.string.backup_named_active, active.name))
    if (sync.requiresEnrollment) {
        if (sync.failed) NamedCursorSyncRetry(sync, executor, enabled, clearLegacy)
    } else {
        OutlinedButton(enabled = enabled, onClick = {
            executor.run(R.string.backup_named_sync_failed) {
                sync.load()
                choosing = sync.profiles != null && !sync.requiresEnrollment
            }
        }) {
            Text(stringResource(R.string.backup_profiles_action))
        }
    }
    if (pickerVisible(choosing, creating)) {
        NamedCursorPicker(profiles, active, enabled, {
            choosing = false
        }, { creating = true }) { id ->
            executor.run(R.string.backup_named_sync_failed) {
                sync.select(id)
                if (sync.selected == id) {
                    clearLegacy()
                    choosing = false
                }
            }
        }
    }
    if (creating) {
        NewNamedCursorProfile(enabled, dismiss = { creating = false }) { name ->
            executor.run(R.string.backup_named_sync_failed) {
                sync.create(name)
                if (!sync.failed) {
                    clearLegacy()
                    choosing = false
                    creating = false
                }
            }
        }
    }
    NamedAccountLibrary(sync, active, operations, executor, canStart, feedback)
}

@Composable
private fun NamedCursorSyncRetry(
    sync: NamedCursorSync,
    executor: BackupActionRunner,
    enabled: Boolean,
    clearLegacy: () -> Unit
) {
    OutlinedButton(
        modifier = Modifier.testTag("named-cursor-sync-start"),
        enabled = enabled,
        onClick = {
            executor.run(R.string.backup_named_sync_failed) {
                sync.load()
                if (!sync.requiresEnrollment) clearLegacy()
            }
        }
    ) {
        Text(stringResource(R.string.backup_named_retry))
    }
}

private fun pickerVisible(choosing: Boolean, creating: Boolean): Boolean = choosing && !creating

@Composable
private fun NamedCursorQueueStatus(sync: NamedCursorSync) {
    if (sync.pending > 0) {
        Text(stringResource(R.string.backup_named_pending, sync.pending))
    }
    val error = when {
        sync.queueFailed -> R.string.backup_named_pending_unstored
        sync.pendingConflict -> R.string.backup_named_pending_conflict
        sync.failed && sync.pending == 0 -> R.string.backup_named_sync_failed
        else -> null
    }
    if (error != null) Text(stringResource(error))
    val detail = sync.failureDetails
    var expanded by remember(sync, detail) { mutableStateOf(false) }
    if (sync.failed && detail != null) {
        TextButton(
            onClick = { expanded = !expanded },
            modifier = Modifier.testTag("named-cursor-sync-details")
        ) { Text(stringResource(R.string.backup_named_details)) }
        if (expanded) Text(detail)
    }
}

@Composable
internal fun NamedCursorPicker(
    profiles: List<NamedCursorProfile>?,
    active: NamedCursorProfile?,
    enabled: Boolean,
    dismiss: () -> Unit,
    create: () -> Unit,
    select: (java.util.UUID) -> Unit
) {
    var pending by remember(profiles, active?.id) { mutableStateOf(active?.id) }
    val candidate = pending?.takeIf { id ->
        id != active?.id && profiles?.any { it.id == id } == true
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.backup_profiles_title)) },
        text = {
            Column {
                if (profiles == null) Text(stringResource(R.string.backup_profiles_unavailable))
                LazyColumn(Modifier.heightIn(max = 220.dp)) {
                    items(profiles.orEmpty(), key = { it.id }) { profile ->
                        TextButton(
                            enabled = enabled,
                            onClick = { pending = profile.id },
                            modifier = Modifier.semantics { selected = profile.id == pending }
                        ) { Text(profile.name) }
                    }
                }
                TextButton(onClick = create, enabled = enabled && profiles != null) {
                    Text(stringResource(R.string.backup_named_new))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = enabled && candidate != null, onClick = {
                candidate?.let(select)
            }) {
                Text(stringResource(R.string.backup_named_confirm_choice))
            }
        },
        dismissButton = {
            TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}

@Composable
private fun NewNamedCursorProfile(enabled: Boolean, dismiss: () -> Unit, create: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    val valid = runCatching { validateProfileName(name) }.getOrNull()
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.backup_named_new)) },
        text = {
            OutlinedTextField(
                name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.backup_named_name)) },
                singleLine = true
            )
        },
        confirmButton = {
            TextButton(enabled = enabled && valid != null, onClick = { valid?.let(create) }) {
                Text(stringResource(android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}

@Composable
private fun NamedAccountLibrary(
    sync: NamedCursorSync,
    active: NamedCursorProfile?,
    operations: StudioBackupOperations,
    executor: BackupActionRunner,
    canStart: () -> Boolean,
    feedback: AccountBackupFeedback
) {
    if (active == null || !sync.active()) return
    val selection = sync.copySelection(active.id) ?: return
    fun authorized() = sync.copySelection(active.id) === selection && sync.allows(active.id)
    var restored by remember(sync, selection) { mutableStateOf<PrivateCursorAutoRestore?>(null) }
    LaunchedEffect(sync, selection, active) {
        val archive = withContext(Dispatchers.IO) {
            recoverOperation(onFailure = { null }) {
                active.archive().takeIf { authorized() }
            }
        }
        val existing = restored
        restored = when {
            archive == null || !authorized() -> null
            existing == null -> PrivateCursorAutoRestore(
                archive,
                sync.copyScope(active.id),
                backUpForRemoval = { copy ->
                    authorized() && sync.backUpDeviceCopy(selection, copy)
                },
                removeFromAccount = { expected, ids ->
                    sync.removeAccountMembers(selection, expected, ids)
                }
            ) { authorized() }
            else -> existing.apply { refreshArchive(archive) }
        }
    }
    CompositionLocalProvider(LocalAutomaticallyRestoredDesigns provides restored) {
        RestoredAccountDesigns(operations, executor, canStart, feedback)
    }
}
