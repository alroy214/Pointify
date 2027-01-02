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
import com.alroy.pointify.core.recoverOperation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Verified, in-memory only archive; it is never installed into the global Studio automatically. */
internal class PrivateCursorAutoRestore(
    archive: StudioBackupArchive,
    val scope: String,
    val backUpForRemoval: (suspend (AccountCopyBackup) -> Boolean)? = null,
    private val removeFromAccount: (suspend (StudioBackupArchive, Set<String>) -> StudioBackupArchive?)? = null,
    val authorized: () -> Boolean
) {
    var archive by mutableStateOf(archive)
        private set
    internal var editor: DefaultAccountArchiveEditor? = null

    val canRemoveDevice: Boolean get() = editor != null || backUpForRemoval != null
    val canRemoveAccount: Boolean get() = editor != null || removeFromAccount != null

    internal fun refreshArchive(current: StudioBackupArchive) {
        if (authorized()) archive = current
    }

    suspend fun backupBeforeRemoval(expected: StudioBackupArchive, copy: AccountCopyBackup): Boolean {
        if (!authorized() || !archive.matchesMember(expected, copy.source.id)) return false
        val current = editor ?: return backUpForRemoval?.invoke(copy) ?: false
        val updated = current.backup(expected, copy)
        return if (updated != null && authorized()) {
            archive = updated
            true
        } else {
            false
        }
    }

    suspend fun removeAccount(expected: StudioBackupArchive, ids: Set<String>): Boolean {
        val current = editor
        val updated = if (current == null) removeFromAccount?.invoke(expected, ids) else current.remove(expected, ids)
        return if (updated != null && authorized()) {
            archive = updated
            true
        } else {
            false
        }
    }
}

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
            val restored = PrivateCursorAutoRestore(
                archive,
                scope,
                authorized = ::authorized
            ).apply {
                editor = DefaultAccountArchiveEditor(gateway, identity.session, ::authorized)
            }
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

private data class AccountRemovalIntent(val rows: List<AccountCopyRow>, val archive: StudioBackupArchive)

private fun freezeRemoval(archive: StudioBackupArchive, targets: List<AccountCopyRow>): AccountRemovalIntent {
    val witness = archive.removalWitness()
    val rows = targets.map { row ->
        row.copy(pointer = witness.metadata.saved.single { it.id == row.pointer.id })
    }
    return AccountRemovalIntent(rows, witness)
}

internal fun StudioBackupArchive.removalWitness(): StudioBackupArchive {
    val pointers = metadata.saved.map { pointer ->
        val recipe = pointer.design.expertRecipe
        pointer.copy(design = pointer.design.copy(expertRecipe = recipe?.copy(tokens = recipe.tokens.toList())))
    }
    return StudioBackupArchive(
        metadata.copy(
            saved = pointers,
            favorites = metadata.favorites.toSet(),
            linkedImageIds = metadata.linkedImageIds.toSet(),
            settings = metadata.settings.copy(personalColors = metadata.settings.personalColors.toList())
        ),
        images.mapValues { (_, bytes) -> bytes.copyOf() }
    )
}

internal class AccountCopyActions(
    val selected: Set<String>,
    val local: Set<String>,
    val exact: Set<String>,
    val enabled: Boolean,
    val select: (String) -> Unit,
    val download: (List<AccountCopyRow>) -> Unit,
    val remove: (List<AccountCopyRow>) -> Unit,
    val unresolved: Set<String> = emptySet(),
    val changed: Set<String> = emptySet(),
    val missing: Set<String> = emptySet(),
    val canRemoveDevice: Boolean = false,
    val canRemoveAccount: Boolean = false,
    val checking: Boolean = false,
    val recheck: () -> Unit = {}
) {
    fun canRemove(row: AccountCopyRow): Boolean =
        canRemoveAccount || (canRemoveDevice && row.key in local)
}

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
    val state by store.states.collectAsStateWithLifecycle(initialValue = null)
    val archive = restored.archive
    val rows = remember(restored, archive) {
        archive.metadata.saved.map { pointer ->
            AccountCopyRow(pointer, accountCopyKey(restored.scope, pointer.id))
        }
    }
    var selected by remember(restored) { mutableStateOf(emptySet<String>()) }
    var removal by remember(restored) { mutableStateOf<AccountRemovalIntent?>(null) }
    var checkRequest by remember(restored) { mutableStateOf(0) }
    val observation = rememberAccountCopyPresence(
        restored,
        archive,
        rows,
        state,
        operations,
        checkRequest
    )
    val presence = observation.presence
    val work = AccountCopyWork(restored, operations, executor, feedback)
    val actions = AccountCopyActions(
        selected,
        presence.local,
        presence.exact,
        enabled && state != null,
        select = { key -> selected = if (key in selected) selected - key else selected + key },
        download = { rowsToCopy -> work.download(rowsToCopy) { selected = selected - it } },
        remove = { targets ->
            if (restored.canRemoveAccount) {
                removal = freezeRemoval(archive, targets)
            } else {
                val localTargets = targets.filter { it.key in presence.local }
                work.remove(archive, localTargets) { selected = selected - it }
            }
        },
        unresolved = presence.unresolved,
        changed = presence.changed,
        missing = presence.missing,
        canRemoveDevice = restored.canRemoveDevice,
        canRemoveAccount = restored.canRemoveAccount,
        checking = observation.checking,
        recheck = { checkRequest++ }
    )
    AccountDesignList(archive, rows, actions, dismiss, feedback.message)
    AccountCopyRemovalConfirmation(
        removal,
        actions,
        work,
        clearRemoval = { removal = null },
        onRemoved = { selected = selected - it }
    )
}

@Composable
private fun AccountCopyRemovalConfirmation(
    removal: AccountRemovalIntent?,
    actions: AccountCopyActions,
    work: AccountCopyWork,
    clearRemoval: () -> Unit,
    onRemoved: (Set<String>) -> Unit
) {
    if (removal != null) {
        AccountRemovalDialog(
            selection = removal.rows,
            local = actions.local,
            enabled = actions.enabled,
            canRemoveDevice = actions.canRemoveDevice,
            canRemoveAccount = actions.canRemoveAccount,
            dismiss = clearRemoval,
            removeDevice = { targets ->
                clearRemoval()
                work.remove(removal.archive, targets, onRemoved)
            },
            removeAccount = { targets ->
                clearRemoval()
                work.removeAccount(removal.archive, targets, onRemoved)
            }
        )
    }
}

private data class AccountPresenceObservation(
    val presence: AccountDesignPresence,
    val checking: Boolean
)

@Composable
private fun rememberAccountCopyPresence(
    restored: PrivateCursorAutoRestore,
    archive: StudioBackupArchive,
    rows: List<AccountCopyRow>,
    state: StudioState?,
    operations: StudioBackupOperations,
    checkRequest: Int
): AccountPresenceObservation {
    // A real snapshot change or explicit recheck starts a fresh read of local image proof.
    // Never poll, fetch the account again, or retain stale presence while checking.
    var observation by remember(restored, archive, rows, state, checkRequest) {
        mutableStateOf(AccountPresenceObservation(accountCopyPresence(rows, null), true))
    }
    LaunchedEffect(restored, archive, rows, state, checkRequest) {
        val observed = state ?: return@LaunchedEffect
        val presence = withContext(Dispatchers.IO) {
            recoverOperation(onFailure = { accountCopyPresence(rows, null) }) {
                if (!restored.authorized()) {
                    accountCopyPresence(rows, null)
                } else {
                    accountCopyPresence(
                        rows,
                        observed,
                        operations.accountContentComparator(archive)
                    )
                        .takeIf { restored.authorized() } ?: accountCopyPresence(rows, null)
                }
            }
        }
        observation = AccountPresenceObservation(presence, false)
    }
    return observation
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

    fun remove(expected: StudioBackupArchive, rows: List<AccountCopyRow>, done: (Set<String>) -> Unit) {
        if (!restored.canRemoveDevice) return
        executor.run(R.string.backup_restore_failed) {
            val keys = rows.mapNotNull { row ->
                val removed = recoverOperation(onFailure = { false }) {
                    if (!restored.archive.matchesMember(expected, row.pointer.id)) {
                        false
                    } else {
                        val archive = expected.only(row.pointer)
                        operations.backUpAndRemoveAccountDesign(
                            archive,
                            row.key,
                            restored.authorized,
                            { copy -> restored.backupBeforeRemoval(expected, copy) }
                        )
                    }
                }
                row.key.takeIf { removed }
            }.toSet()
            feedback.message = if (keys.size == rows.size) null else R.string.backup_restore_failed
            done(keys)
        }
    }

    fun removeAccount(
        expected: StudioBackupArchive,
        rows: List<AccountCopyRow>,
        done: (Set<String>) -> Unit
    ) {
        if (!restored.canRemoveAccount) return
        executor.run(R.string.backup_restore_failed) {
            val removed = recoverOperation(onFailure = { false }) {
                val selectedCurrent = rows.all { row ->
                    expected.metadata.saved.singleOrNull { it.id == row.pointer.id } == row.pointer
                }
                val ids = rows.map { it.pointer.id }.toSet()
                selectedCurrent && restored.removeAccount(expected, ids)
            }
            feedback.message = if (removed) null else R.string.account_design_remove_failed
            if (removed) done(rows.map { it.key }.toSet())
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
