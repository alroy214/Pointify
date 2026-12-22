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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.alroy.pointify.core.AccountCopyBackup
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioBackupArchive
import com.alroy.pointify.core.StudioBackupFiles
import com.alroy.pointify.core.StudioBackupOperations
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.recoverOperation
import com.alroy.pointify.core.verifiedAccountCopy
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Verified, in-memory only archive; it is never installed into the global Studio automatically. */
internal class PrivateCursorAutoRestore(
    val archive: StudioBackupArchive,
    val scope: String,
    val backUpForRemoval: (suspend (AccountCopyBackup) -> Boolean)? = null,
    val authorized: () -> Boolean
)

internal val LocalAutomaticallyRestoredDesigns =
    staticCompositionLocalOf<PrivateCursorAutoRestore?> { null }

internal val LocalClearDefaultCursorRestore = staticCompositionLocalOf<() -> Unit> { {} }

/**
 * Existing v1 backups represent an account's single default collection, not a named cloud profile.
 * Never associate that payload with another profile, unpack arbitrary profile index data as an
 * archive, or restore preferences or point state into the signed-out/global library.
 */
internal suspend fun readDefaultPrivateCursorDesigns(
    gateway: CloudBackupGateway,
    identity: PrivateCursorRemoteInventory,
    install: PrivateCursorInstallationProfiles
): PrivateCursorAutoRestore? {
    fun activeAccount() = gateway.isCurrent(identity.session) &&
        gateway.privateCursorBinding(identity.session)?.account == identity.account

    fun authorized() = activeAccount() && !install.hasSelection(identity.account) && activeAccount()

    if (!withContext(Dispatchers.IO) { authorized() }) return null
    val snapshot = gateway.review(identity.session)?.takeIf {
        activeAccount() && it.bytes.size in 1..MAX_CLOUD_BACKUP_BYTES
    }
    return snapshot?.let {
        withContext(Dispatchers.IO) {
            val archive = it.bytes.inputStream().use(StudioBackupFiles::read)
            PrivateCursorAutoRestore(archive, accountDesignScope(identity.account, "default"), authorized = ::authorized).takeIf { authorized() }
        }
    }
}

@Composable
internal fun PrivateCursorAutomaticRestore(content: @Composable () -> Unit) {
    val gateway = LocalCloudBackupGateway.current
    if (gateway == null) {
        content()
        return
    }
    val currentSession by gateway.session.collectAsStateWithLifecycle()
    val binding = currentSession?.let(gateway::privateCursorBinding)
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val store = remember(context) { PrivateCursorInstallationProfiles(context) }
    var designs by remember(gateway, currentSession) {
        mutableStateOf<PrivateCursorAutoRestore?>(null)
    }
    LaunchedEffect(gateway, currentSession, binding?.account, lifecycle) {
        if (binding == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            designs = recoverOperation(onFailure = { null }) {
                readDefaultPrivateCursorDesigns(gateway, binding, store)
            }
        }
    }
    val visible = if (binding != null && gateway.isCurrent(binding.session)) designs else null
    CompositionLocalProvider(
        LocalAutomaticallyRestoredDesigns provides visible,
        LocalClearDefaultCursorRestore provides { designs = null },
        content = content
    )
}

@Composable
internal fun RestoredAccountDesigns(
    operations: StudioBackupOperations,
    executor: BackupActionRunner,
    canStart: () -> Boolean,
    feedback: AccountBackupFeedback
) {
    val restored = LocalAutomaticallyRestoredDesigns.current ?: return
    if (restored.archive.metadata.saved.isEmpty()) return
    var showing by remember(restored) { mutableStateOf(false) }
    OutlinedButton(
        onClick = { showing = true },
        modifier = Modifier.testTag("restored-account-designs")
    ) { Text(stringResource(R.string.backup_recent_account_designs)) }
    if (showing) {
        AccountCopyChooser(restored, operations, executor, canStart(), feedback) { showing = false }
    }
}

private data class AccountCopyRow(val pointer: SavedPointer, val key: String)

private class AccountCopyActions(
    val selected: Set<String>,
    val local: Set<String>,
    val enabled: Boolean,
    val select: (String) -> Unit,
    val download: (List<AccountCopyRow>) -> Unit,
    val remove: (List<AccountCopyRow>) -> Unit
)

@Composable
private fun AccountCopyChooser(
    restored: PrivateCursorAutoRestore,
    operations: StudioBackupOperations,
    executor: BackupActionRunner,
    enabled: Boolean,
    feedback: AccountBackupFeedback,
    dismiss: () -> Unit
) {
    val store = rememberAccountCopyStore()
    val state by store.states.collectAsStateWithLifecycle(StudioState())
    val rows = remember(restored, store) {
        restored.archive.metadata.saved.map { pointer ->
            AccountCopyRow(pointer, accountCopyKey(restored, pointer, store))
        }
    }
    var selected by remember(restored) { mutableStateOf(emptySet<String>()) }
    var removal by remember(restored) { mutableStateOf<List<AccountCopyRow>>(emptyList()) }
    val local = rows.filter { state.verifiedAccountCopy(it.key, it.pointer) != null }.mapTo(mutableSetOf()) { it.key }
    val actions = AccountCopyActions(
        selected, local, enabled,
        select = { key -> selected = if (key in selected) selected - key else selected + key },
        download = { chosen ->
            executor.run(R.string.backup_restore_failed) {
                val count = chosen.count { row ->
                    recoverOperation(onFailure = { false }) {
                        operations.copyAccountDesign(restored.archive.only(row.pointer), row.key, restored.authorized)
                    }
                }
                feedback.message = if (count == chosen.size) R.string.backup_restored else R.string.backup_restore_failed
                if (count == chosen.size) selected = selected - chosen.map { it.key }.toSet()
            }
        },
        remove = { removal = it }
    )
    AccountDesignList(restored.archive, rows, actions, dismiss)
    if (removal.isNotEmpty()) {
        AccountRemovalDialog(removal, local, enabled && restored.backUpForRemoval != null, dismiss = { removal = emptyList() }) { targets ->
            removal = emptyList()
            executor.run(R.string.backup_restore_failed) {
                val backup = checkNotNull(restored.backUpForRemoval)
                val successes = targets.filter { row ->
                    recoverOperation(onFailure = { false }) {
                        operations.backUpAndRemoveAccountDesign(
                            restored.archive.only(row.pointer), row.key, restored.authorized, backup
                        )
                    }
                }
                feedback.message = if (successes.size == targets.size) null else R.string.backup_restore_failed
                selected = selected - successes.map { it.key }.toSet()
            }
        }
    }
}

@Composable
private fun rememberAccountCopyStore(): StudioStore {
    val context = LocalContext.current.applicationContext
    return remember(context) { StudioStore(context) }
}

@Composable
private fun AccountDesignList(
    archive: StudioBackupArchive,
    rows: List<AccountCopyRow>,
    actions: AccountCopyActions,
    dismiss: () -> Unit
) {
    val selected = rows.filter { it.key in actions.selected }
    val downloads = selected.filterNot { it.key in actions.local }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.backup_recent_account_designs)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.backup_recent_account_designs_hint))
                LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(rows, key = { it.key }) { AccountDesignRow(archive, it, actions) }
                }
                if (selected.isNotEmpty()) Row {
                    TextButton(enabled = actions.enabled && downloads.isNotEmpty(), onClick = { actions.download(downloads) }) {
                        Text(stringResource(R.string.account_design_download_selected))
                    }
                    TextButton(enabled = actions.enabled, onClick = { actions.remove(selected) }) {
                        Text(stringResource(R.string.account_design_remove_selected))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.account_design_close)) } }
    )
}

@Composable
private fun AccountDesignRow(archive: StudioBackupArchive, row: AccountCopyRow, actions: AccountCopyActions) {
    val onDevice = row.key in actions.local
    Card(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            Checkbox(
                checked = row.key in actions.selected,
                onCheckedChange = { actions.select(row.key) },
                enabled = actions.enabled,
                modifier = Modifier.semantics { contentDescription = row.pointer.name }
            )
            AccountPointerThumbnail(archive, row.pointer)
            Text(row.pointer.name, Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (onDevice) {
                val label = stringResource(R.string.account_design_on_device)
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Check, label, tint = MaterialTheme.colorScheme.primary)
                }
            } else {
                val label = stringResource(R.string.backup_copy_account_design, row.pointer.name)
                IconButton(
                    onClick = { actions.download(listOf(row)) }, enabled = actions.enabled,
                    modifier = Modifier.semantics { contentDescription = label }
                ) { ActionGlyph(StudioGlyph.Import) }
            }
            val remove = stringResource(R.string.account_design_remove_selected)
            IconButton(
                onClick = { actions.remove(listOf(row)) }, enabled = actions.enabled,
                modifier = Modifier.semantics { contentDescription = remove }
            ) { ActionGlyph(StudioGlyph.Remove) }
        }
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
                PointerRenderer.render(pointer.design, PointerLimits.PREVIEW_DENSITY, imported).bitmap.asImageBitmap()
            }
        }
    }
    Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it, null, Modifier.size(28.dp)) }
    }
}

@Composable
private fun AccountRemovalDialog(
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
                TextButton(onClick = {}, enabled = false) { Text(stringResource(R.string.account_design_server_unavailable)) }
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = {
            TextButton(enabled = enabled && targets.isNotEmpty(), onClick = { remove(targets) }) {
                Text(stringResource(R.string.account_design_remove_device))
            }
        }
    )
}

internal fun accountDesignScope(account: PrivateCursorAccount, profile: String): String =
    accountCopyDigest(listOf(account.uid, account.createdAtMillis.toString(), profile), null)

private fun accountCopyKey(restored: PrivateCursorAutoRestore, pointer: SavedPointer, store: StudioStore): String =
    accountCopyDigest(
        listOf(restored.scope, pointer.id, pointer.name, store.encodeDraftSnapshot(pointer.design)),
        pointer.design.imageId?.let(restored.archive.images::getValue)
    )

private fun accountCopyDigest(fields: List<String>, image: ByteArray?): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fields.forEach {
        val bytes = it.toByteArray(Charsets.UTF_8)
        digest.update(bytes.size.toString().toByteArray(Charsets.UTF_8))
        digest.update(':'.code.toByte())
        digest.update(bytes)
    }
    image?.let(digest::update)
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

private fun StudioBackupArchive.only(pointer: SavedPointer): StudioBackupArchive {
    val ids = setOfNotNull(pointer.design.imageId)
    return StudioBackupArchive(
        metadata.copy(
            saved = listOf(pointer),
            favorites = metadata.favorites.intersect(setOf(pointer.id)),
            linkedImageIds = ids
        ),
        images.filterKeys { it in ids }
    )
}
