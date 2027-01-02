package com.alroy.pointify

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioBackupArchive
import com.alroy.pointify.core.recoverOperation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun AccountDesignList(
    archive: StudioBackupArchive,
    rows: List<AccountCopyRow>,
    actions: AccountCopyActions,
    dismiss: () -> Unit,
    feedback: Int? = null
) {
    val selected = rows.filter { it.key in actions.selected }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.backup_recent_account_designs)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.backup_recent_account_designs_hint))
                LazyColumn(
                    Modifier.heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(rows, key = { it.key }) { AccountDesignRow(archive, it, actions) }
                }
                feedback?.let { BackupResultStatus(it) }
                if (actions.enabled && !actions.canRemoveAccount && !actions.canRemoveDevice) {
                    Text(stringResource(R.string.account_design_remove_unavailable))
                }
            }
        },
        // Keep selected actions outside the scrollable list so the next action is visible.
        dismissButton = {
            TextButton(onClick = dismiss) { Text(stringResource(R.string.account_design_close)) }
        },
        confirmButton = { AccountBulkActions(selected, actions) }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountBulkActions(selected: List<AccountCopyRow>, actions: AccountCopyActions) {
    val downloads = selected.filter { it.key in actions.missing }
    FlowRow(horizontalArrangement = Arrangement.End) {
        if (downloads.isNotEmpty()) {
            TextButton(enabled = actions.enabled, onClick = { actions.download(downloads) }) {
                Text(stringResource(R.string.account_design_download_selected))
            }
        }
        if (selected.any { it.key in actions.unresolved }) {
            TextButton(enabled = actions.enabled && !actions.checking, onClick = actions.recheck) {
                Text(stringResource(R.string.account_design_recheck))
            }
        }
        if (selected.any(actions::canRemove)) {
            TextButton(enabled = actions.enabled, onClick = { actions.remove(selected) }) {
                Text(stringResource(R.string.account_design_remove_selected))
            }
        }
    }
}

@Composable
private fun AccountDesignRow(
    archive: StudioBackupArchive,
    row: AccountCopyRow,
    actions: AccountCopyActions
) {
    Card(Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 4.dp)
        ) {
            val select = stringResource(R.string.account_design_select, row.pointer.name)
            Checkbox(
                checked = row.key in actions.selected,
                onCheckedChange = { actions.select(row.key) },
                enabled = actions.enabled,
                modifier = Modifier.semantics { contentDescription = select }
            )
            AccountPointerThumbnail(archive, row.pointer)
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(row.pointer.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    accountPresenceLabel(row, actions),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            AccountDownloadOrStatus(row, actions)
            if (actions.canRemove(row)) {
                val remove = stringResource(R.string.account_design_remove_selected)
                IconButton(
                    onClick = { actions.remove(listOf(row)) },
                    enabled = actions.enabled,
                    modifier = Modifier.semantics { contentDescription = remove }
                ) { ActionGlyph(StudioGlyph.Remove) }
            }
        }
    }
}

@Composable
private fun AccountDownloadOrStatus(row: AccountCopyRow, actions: AccountCopyActions) {
    if (row.key in actions.exact) {
        val label = stringResource(
            if (row.key in actions.local) {
                R.string.account_design_on_device
            } else {
                R.string.account_design_equivalent
            }
        )
        Box(
            Modifier.size(48.dp).semantics { contentDescription = label },
            contentAlignment = Alignment.Center
        ) { Text("✓", color = MaterialTheme.colorScheme.primary) }
    } else if (row.key in actions.unresolved && !actions.checking) {
        val label = stringResource(R.string.account_design_recheck_row, row.pointer.name)
        IconButton(
            onClick = actions.recheck,
            enabled = actions.enabled,
            modifier = Modifier.semantics { contentDescription = label }
        ) { ActionGlyph(StudioGlyph.Reset) }
    } else if (row.key !in actions.missing) {
        val label = if (row.key in actions.changed) {
            stringResource(
                if (row.key in actions.local) {
                    R.string.account_design_device_changed
                } else {
                    R.string.account_design_similar_changed
                }
            )
        } else {
            stringResource(
                if (actions.checking) {
                    R.string.account_design_checking
                } else {
                    R.string.account_design_device_unknown
                }
            )
        }
        Box(
            Modifier.size(48.dp).semantics { contentDescription = label },
            contentAlignment = Alignment.Center
        ) { ActionGlyph(StudioGlyph.Info) }
    } else {
        val label = stringResource(R.string.backup_copy_account_design, row.pointer.name)
        IconButton(
            onClick = { actions.download(listOf(row)) },
            enabled = actions.enabled,
            modifier = Modifier.semantics { contentDescription = label }
        ) { ActionGlyph(StudioGlyph.Import) }
    }
}

@Composable
private fun accountPresenceLabel(row: AccountCopyRow, actions: AccountCopyActions): String {
    val device = when {
        row.key in actions.exact && row.key in actions.local -> R.string.account_design_on_device
        row.key in actions.exact -> R.string.account_design_equivalent
        row.key in actions.changed && row.key in actions.local ->
            R.string.account_design_device_changed
        row.key in actions.changed -> R.string.account_design_similar_changed
        row.key in actions.missing -> R.string.account_design_not_on_device
        actions.checking -> R.string.account_design_checking
        else -> R.string.account_design_device_unknown
    }
    return stringResource(R.string.account_design_presence, stringResource(device))
}

@Composable
private fun AccountPointerThumbnail(archive: StudioBackupArchive, pointer: SavedPointer) {
    val bitmap by produceState<ImageBitmap?>(null, archive, pointer) {
        value = withContext(Dispatchers.Default) {
            recoverOperation(onFailure = { null }) {
                val imported = pointer.design.imageId?.let { id ->
                    val bytes = archive.images.getValue(id)
                    checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                }
                val rendered = PointerRenderer.render(
                    pointer.design,
                    PointerLimits.PREVIEW_DENSITY,
                    imported
                )
                rendered.bitmap.asImageBitmap()
            }
        }
    }
    Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it, null, Modifier.size(28.dp)) }
    }
}

@Composable
internal fun AccountRemovalDialog(
    selection: List<AccountCopyRow>,
    local: Set<String>,
    enabled: Boolean,
    canRemoveDevice: Boolean,
    canRemoveAccount: Boolean,
    dismiss: () -> Unit,
    removeDevice: (List<AccountCopyRow>) -> Unit,
    removeAccount: (List<AccountCopyRow>) -> Unit
) {
    val targets = selection.filter { it.key in local }
    val localAction = canRemoveDevice && targets.isNotEmpty()
    var confirming by remember(selection) { mutableStateOf(!localAction && canRemoveAccount) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.account_design_remove_selected)) },
        text = {
            if (confirming) {
                Text(stringResource(R.string.account_design_remove_account_confirm))
            } else if (localAction || canRemoveAccount) {
                Column {
                    if (localAction) {
                        TextButton(enabled = enabled, onClick = { removeDevice(targets) }) {
                            Text(stringResource(R.string.account_design_remove_device))
                        }
                    }
                    if (canRemoveAccount) {
                        TextButton(enabled = enabled, onClick = { confirming = true }) {
                            Text(stringResource(R.string.account_design_remove_account))
                        }
                    }
                }
            } else {
                Text(stringResource(R.string.account_design_remove_unavailable))
            }
        },
        dismissButton = {
            TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) }
        },
        confirmButton = {
            if (confirming && canRemoveAccount) {
                TextButton(enabled = enabled, onClick = { removeAccount(selection) }) {
                    Text(stringResource(R.string.account_design_remove_account))
                }
            }
        }
    )
}
