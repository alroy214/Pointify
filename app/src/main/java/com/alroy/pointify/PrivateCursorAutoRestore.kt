package com.alroy.pointify

import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.alroy.pointify.core.AccountCopyBackup
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioBackupArchive
import com.alroy.pointify.core.StudioBackupFiles
import com.alroy.pointify.core.StudioBackupOperations
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.linkedAccountCopy
import com.alroy.pointify.core.recoverOperation
import com.alroy.pointify.core.verifiedAccountCopy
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
            val scope = accountDesignScope(identity.account, "default")
            val restored = PrivateCursorAutoRestore(archive, scope, authorized = ::authorized)
            restored.takeIf { authorized() }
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
        AccountCopyChooser(restored, operations, executor, canStart(), feedback) {
            showing = false
        }
    }
}

internal data class AccountCopyRow(val pointer: SavedPointer, val key: String)

internal class AccountCopyActions(
    val selected: Set<String>,
    val local: Set<String>,
    val exact: Set<String>,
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
    val rows = remember(restored) {
        restored.archive.metadata.saved.map { pointer ->
            AccountCopyRow(pointer, accountCopyKey(restored.scope, pointer.id))
        }
    }
    var selected by remember(restored) { mutableStateOf(emptySet<String>()) }
    var removal by remember(restored) { mutableStateOf<List<AccountCopyRow>>(emptyList()) }
    val local = rows.mapNotNull { row ->
        row.key.takeIf { state.linkedAccountCopy(it) != null }
    }.toSet()
    val exact = rows.mapNotNull { row ->
        row.key.takeIf { state.verifiedAccountCopy(it, row.pointer) != null }
    }.toSet()
    val work = AccountCopyWork(restored, operations, executor, feedback)
    val actions = AccountCopyActions(
        selected,
        local,
        exact,
        enabled,
        select = { key -> selected = if (key in selected) selected - key else selected + key },
        download = { rowsToCopy -> work.download(rowsToCopy) { selected = selected - it } },
        remove = { removal = it }
    )
    AccountDesignList(restored.archive, rows, actions, dismiss)
    if (removal.isNotEmpty()) {
        AccountRemovalDialog(
            removal,
            local,
            enabled && restored.backUpForRemoval != null,
            dismiss = { removal = emptyList() }
        ) { targets ->
            removal = emptyList()
            work.remove(targets) { selected = selected - it }
        }
    }
}

private class AccountCopyWork(
    private val restored: PrivateCursorAutoRestore,
    private val operations: StudioBackupOperations,
    private val executor: BackupActionRunner,
    private val feedback: AccountBackupFeedback
) {
    fun download(rows: List<AccountCopyRow>, done: (Set<String>) -> Unit) {
        executor.run(R.string.backup_restore_failed) {
            val keys = rows.mapNotNull { row ->
                val copied = recoverOperation(onFailure = { false }) {
                    val archive = restored.archive.only(row.pointer)
                    operations.copyAccountDesign(archive, row.key, restored.authorized)
                }
                row.key.takeIf { copied }
            }.toSet()
            feedback.message = if (keys.size == rows.size) {
                R.string.backup_restored
            } else {
                R.string.backup_restore_failed
            }
            done(keys)
        }
    }

    fun remove(rows: List<AccountCopyRow>, done: (Set<String>) -> Unit) {
        val backup = restored.backUpForRemoval ?: return
        executor.run(R.string.backup_restore_failed) {
            val keys = rows.mapNotNull { row ->
                val removed = recoverOperation(onFailure = { false }) {
                    val archive = restored.archive.only(row.pointer)
                    operations.backUpAndRemoveAccountDesign(
                        archive,
                        row.key,
                        restored.authorized,
                        backup
                    )
                }
                row.key.takeIf { removed }
            }.toSet()
            feedback.message = if (keys.size == rows.size) null else R.string.backup_restore_failed
            done(keys)
        }
    }
}

@Composable
private fun rememberAccountCopyStore(): StudioStore {
    val context = LocalContext.current.applicationContext
    return remember(context) { StudioStore(context) }
}

internal fun accountDesignScope(account: PrivateCursorAccount, profile: String): String =
    accountCopyDigest(listOf(account.uid, account.createdAtMillis.toString(), profile))

private fun accountCopyKey(scope: String, designId: String): String =
    accountCopyDigest(listOf(scope, designId))

private fun accountCopyDigest(fields: List<String>): String =
    digestNamedPayload(fields.joinToString("") { "${it.length}:$it" }.toByteArray(Charsets.UTF_8))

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
