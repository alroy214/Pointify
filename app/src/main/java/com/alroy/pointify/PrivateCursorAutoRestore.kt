package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioBackupArchive
import com.alroy.pointify.core.StudioBackupFiles
import com.alroy.pointify.core.StudioBackupOperations
import com.alroy.pointify.core.recoverOperation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Verified, in-memory only archive; it is never installed into the global Studio automatically. */
internal class PrivateCursorAutoRestore(
    val archive: StudioBackupArchive,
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
            PrivateCursorAutoRestore(archive, ::authorized).takeIf { authorized() }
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
    val designs = restored.archive.metadata.saved
    if (designs.isEmpty()) return
    var showing by remember(restored) { mutableStateOf(false) }
    OutlinedButton(onClick = {
        showing = true
    }, modifier = Modifier.testTag("restored-account-designs")) {
        Text(stringResource(R.string.backup_recent_account_designs))
    }
    if (showing) {
        RestoredDesignList(
            designs,
            canCopy = canStart(),
            onDismiss = { showing = false }
        ) { pointer ->
            executor.run(R.string.backup_restore_failed) {
                operations.restore(
                    restored.archive.only(pointer),
                    restoreAppearance = false,
                    authorized = restored.authorized
                ) { }
                feedback.message = R.string.backup_restored
                showing = false
            }
        }
    }
}

@Composable
private fun RestoredDesignList(
    designs: List<SavedPointer>,
    canCopy: Boolean,
    onDismiss: () -> Unit,
    copyToDevice: (SavedPointer) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.backup_recent_account_designs)) },
        text = {
            Column {
                Text(stringResource(R.string.backup_recent_account_designs_hint))
                LazyColumn(Modifier.heightIn(max = 220.dp)) {
                    items(designs, key = { it.id }) { pointer ->
                        TextButton(onClick = { copyToDevice(pointer) }, enabled = canCopy) {
                            Text(stringResource(R.string.backup_copy_account_design, pointer.name))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) }
        }
    )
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
