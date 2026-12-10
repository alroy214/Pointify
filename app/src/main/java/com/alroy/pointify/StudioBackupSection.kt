package com.alroy.pointify

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.StudioBackupArchive
import com.alroy.pointify.core.StudioBackupFiles
import com.alroy.pointify.core.StudioBackupOperations
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.recoverOperation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

@Composable
internal fun StudioBackupSection(
    state: StudioState,
    canStart: () -> Boolean,
    onBusy: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val operations = remember(context) { StudioBackupOperations(context) }
    val current by rememberUpdatedState(state)
    var pending by remember { mutableStateOf<StudioBackupArchive?>(null) }
    var message by remember { mutableStateOf<Int?>(null) }
    val executor = BackupActionRunner(scope, canStart, onBusy) { message = it }
    val export = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) {
            executor.run(R.string.backup_export_failed) {
                operations.export(uri, current)
                message = R.string.backup_exported
            }
        }
    }
    val restorePicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri !=
                null
            ) {
                executor.run(R.string.backup_invalid_file) { pending = operations.inspect(uri) }
            }
        }
    Panel(stringResource(R.string.backup_title)) {
        Text(stringResource(R.string.backup_description))
        OutlinedButton(
            enabled = canStart(),
            onClick = { export.launch(StudioBackupFiles.FILENAME) }
        ) { Text(stringResource(R.string.backup_export)) }
        OutlinedButton(
            enabled = canStart(),
            onClick = { restorePicker.launch(arrayOf("*/*")) }
        ) { Text(stringResource(R.string.backup_import)) }
        message?.let { Text(stringResource(it)) }
    }
    pending?.let { archive ->
        BackupRestoreReview(
            count = archive.metadata.saved.size,
            enabled = canStart(),
            dismiss = { pending = null },
            restore = { appearance ->
                executor.run(R.string.backup_restore_failed) {
                    pending = null
                    operations.restore(archive, appearance)
                    message = R.string.backup_restored
                }
            }
        )
    }
}

private class BackupActionRunner(
    private val scope: CoroutineScope,
    private val canStart: () -> Boolean,
    private val onBusy: (Boolean) -> Unit,
    private val onMessage: (Int?) -> Unit
) {
    fun run(error: Int, work: suspend () -> Unit) {
        if (!canStart()) return
        onMessage(null)
        onBusy(true)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                recoverOperation(onFailure = { onMessage(error) }) { work() }
            } finally {
                onBusy(false)
            }
        }
    }
}

@Composable
private fun BackupRestoreReview(
    count: Int,
    enabled: Boolean,
    dismiss: () -> Unit,
    restore: (Boolean) -> Unit
) {
    var appearance by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.backup_restore_title)) },
        text = {
            Column {
                Text(pluralStringResource(R.plurals.backup_restore_designs, count, count))
                Row(
                    Modifier.toggleable(appearance, role = Role.Checkbox) { appearance = it }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = appearance, onCheckedChange = null)
                    Text(stringResource(R.string.backup_restore_appearance))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = enabled, onClick = { restore(appearance) }) {
                Text(stringResource(R.string.backup_restore_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}
