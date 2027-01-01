package com.alroy.pointify

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alroy.pointify.core.StudioBackupArchive
import com.alroy.pointify.core.StudioBackupFiles
import com.alroy.pointify.core.StudioBackupOperations
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.recoverOperation
import com.alroy.pointify.notifications.BackupRestoreNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

@Composable
internal fun StudioBackupSection(
    state: StudioState,
    modifier: Modifier,
    canStart: () -> Boolean,
    accountBackup: (@Composable () -> Unit)? = null,
    onBusy: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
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
    BackupActions(
        modifier,
        canStart,
        message,
        export = { export.launch(StudioBackupFiles.FILENAME) },
        pick = { restorePicker.launch(arrayOf("*/*")) }
    ) {
        if (accountBackup !=
            null
        ) {
            accountBackup()
        } else {
            StudioAccountBackupCard(current, canStart, onBusy)
        }
    }
    pending?.let { archive ->
        BackupRestoreReview(
            count = archive.metadata.saved.size,
            enabled = canStart(),
            dismiss = { pending = null },
            restore = { appearance ->
                executor.run(R.string.backup_restore_failed) {
                    pending = null
                    operations.restore(archive, appearance) { restored ->
                        notifyBackupResult(context, lifecycle, restored)
                    }
                    message = R.string.backup_restored
                }
            }
        )
    }
}

@Composable
internal fun rememberStudioAccountBackup(
    state: StudioState,
    canStart: () -> Boolean,
    onBusy: (Boolean) -> Unit
): @Composable () -> Unit {
    val current by rememberUpdatedState(state)
    val start by rememberUpdatedState(canStart)
    val busy by rememberUpdatedState(onBusy)
    return remember {
        movableContentOf { StudioAccountBackupCard(current, { start() }, { busy(it) }) }
    }
}

@Composable
private fun StudioAccountBackupCard(
    state: StudioState,
    canStart: () -> Boolean,
    onBusy: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val operations = remember(context) { StudioBackupOperations(context) }
    val current by rememberUpdatedState(state)
    val feedback = remember { AccountBackupFeedback() }
    val executor = BackupActionRunner(scope, canStart, onBusy) { feedback.message = it }
    PreviewCloudBackup {
        LocalCloudBackupGateway.current?.let { gateway ->
            CompactAccountBackupPanel {
                StudioCloudBackupActions(gateway, executor, canStart, operations, {
                    current
                }, feedback)
                val named = LocalNamedCursorSync.current
                if (named == null) {
                    PrivateCursorProfileReview(gateway, executor, canStart)
                    RestoredAccountDesigns(operations, executor, canStart, feedback)
                } else {
                    NamedCursorProfileControls(named, operations, executor, canStart, feedback)
                }
            }
        }
    }
}

@Composable
private fun CompactAccountBackupPanel(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().testTag("account-backup-card"),
        shape = panelShape,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                stringResource(R.string.backup_account_title),
                style = MaterialTheme.typography.titleMedium
            )
            content()
        }
    }
}

private fun notifyBackupResult(context: Context, lifecycle: Lifecycle, restored: Boolean) {
    val foreground = lifecycle.currentStateFlow.value.isAtLeast(Lifecycle.State.STARTED)
    BackupRestoreNotice.completed(context.applicationContext, foreground, restored)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackupActions(
    modifier: Modifier,
    canStart: () -> Boolean,
    message: Int?,
    export: () -> Unit,
    pick: () -> Unit,
    accountActions: @Composable () -> Unit
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.backup_title), style = MaterialTheme.typography.titleLarge)
        Panel(stringResource(R.string.backup_device_title)) {
            Text(
                stringResource(R.string.backup_device_warning),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(enabled = canStart(), onClick = export) {
                    Text(stringResource(R.string.backup_action_save))
                }
                OutlinedButton(enabled = canStart(), onClick = pick) {
                    Text(stringResource(R.string.backup_action_restore))
                }
            }
            BackupResultStatus(message)
            MiniDivider()
            StudioBackupAlertSetting(canStart)
        }
        accountActions()
    }
}

@Composable
internal fun BackupResultStatus(message: Int?) {
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        message?.let { Text(stringResource(it)) }
    }
}

internal class BackupActionRunner(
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
internal fun BackupRestoreReview(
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
