package com.alroy.pointify

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.produceState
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
    dismiss: () -> Unit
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
                if (selected.isNotEmpty()) AccountBulkActions(selected, actions)
            }
        },
        confirmButton = {
            TextButton(onClick = dismiss) { Text(stringResource(R.string.account_design_close)) }
        }
    )
}

@Composable
private fun AccountBulkActions(selected: List<AccountCopyRow>, actions: AccountCopyActions) {
    val downloads = selected.filterNot { it.key in actions.local }
    Row {
        TextButton(
            enabled = actions.enabled && downloads.isNotEmpty(),
            onClick = { actions.download(downloads) }
        ) {
            Text(stringResource(R.string.account_design_download_selected))
        }
        TextButton(enabled = actions.enabled, onClick = { actions.remove(selected) }) {
            Text(stringResource(R.string.account_design_remove_selected))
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
            Checkbox(
                checked = row.key in actions.selected,
                onCheckedChange = { actions.select(row.key) },
                enabled = actions.enabled,
                modifier = Modifier.semantics { contentDescription = row.pointer.name }
            )
            AccountPointerThumbnail(archive, row.pointer)
            Text(
                row.pointer.name,
                Modifier.weight(1f).padding(horizontal = 8.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            AccountDownloadOrStatus(row, actions)
            val remove = stringResource(R.string.account_design_remove_selected)
            IconButton(
                onClick = { actions.remove(listOf(row)) },
                enabled = actions.enabled,
                modifier = Modifier.semantics { contentDescription = remove }
            ) { ActionGlyph(StudioGlyph.Remove) }
        }
    }
}

@Composable
private fun AccountDownloadOrStatus(row: AccountCopyRow, actions: AccountCopyActions) {
    if (row.key in actions.local) {
        val label = stringResource(R.string.account_design_on_device)
        Box(
            Modifier.size(48.dp).semantics { contentDescription = label },
            contentAlignment = Alignment.Center
        ) {
            if (row.key in actions.exact) {
                Text("✓", color = MaterialTheme.colorScheme.primary)
            } else {
                ActionGlyph(StudioGlyph.Info)
            }
        }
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
    dismiss: () -> Unit,
    remove: (List<AccountCopyRow>) -> Unit
) {
    val targets = selection.filter { it.key in local }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.account_design_remove_selected)) },
        text = {
            Column {
                Text(stringResource(R.string.account_design_remove_device_confirm, targets.size))
                TextButton(onClick = {}, enabled = false) {
                    Text(stringResource(R.string.account_design_server_unavailable))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) }
        },
        confirmButton = {
            TextButton(enabled = enabled && targets.isNotEmpty(), onClick = { remove(targets) }) {
                Text(stringResource(R.string.account_design_remove_device))
            }
        }
    )
}
