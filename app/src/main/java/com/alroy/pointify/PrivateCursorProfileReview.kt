package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Explicit server read and installation-only selection. No remote write or restore. */
@Composable
internal fun PrivateCursorProfileReview(
    gateway: CloudBackupGateway,
    executor: BackupActionRunner,
    canStart: () -> Boolean
) {
    val clearDefaultRestore = LocalClearDefaultCursorRestore.current
    val session by gateway.session.collectAsStateWithLifecycle()
    val candidate = session?.let(gateway::privateCursorBinding) ?: return
    val context = LocalContext.current.applicationContext
    val store = remember(context) { PrivateCursorInstallationProfiles(context) }
    val inventory = remember(gateway, candidate.session) {
        PrivateCursorInventory().apply { replaceSession(candidate.account) }
    }
    var review by remember(gateway, candidate.session) {
        mutableStateOf<ProfileReviewResult?>(null)
    }
    OutlinedButton(enabled = canStart(), onClick = {
        review = null
        executor.run(R.string.backup_profiles_unavailable) {
            val result = readProfileReview(gateway, inventory, candidate, store)
            if (gateway.isCurrent(candidate.session)) review = result
        }
    }) {
        Text(stringResource(R.string.backup_profiles_action))
    }
    review?.takeIf { gateway.isCurrent(candidate.session) }?.let { result ->
        ProfileReviewDialog(result, canStart(), dismiss = { review = null }) { selected ->
            executor.run(R.string.backup_profiles_unavailable) {
                if (!gateway.isCurrent(candidate.session) || review !== result) return@run
                val available = result as? ProfileReviewResult.Available ?: return@run
                val saved = persistProfileChoice(gateway, candidate, available, selected, store)
                if (saved && gateway.isCurrent(candidate.session) && review === result) {
                    clearDefaultRestore()
                    inventory.select(selected.profileId)
                    review = null
                }
            }
        }
    }
}

private suspend fun readProfileReview(
    gateway: CloudBackupGateway,
    inventory: PrivateCursorInventory,
    binding: PrivateCursorRemoteInventory,
    store: PrivateCursorInstallationProfiles
): ProfileReviewResult {
    if (!refreshPrivateCursorInventory(gateway, inventory, binding)) {
        return ProfileReviewResult.Unavailable
    }
    val profiles = inventory.profiles
    val saved = withContext(Dispatchers.IO) {
        if (gateway.isCurrent(binding.session) && profiles.isNotEmpty()) {
            store.restoreSelection(binding.account, profiles)
        } else {
            null
        }
    }
    if (gateway.isCurrent(binding.session)) saved?.let { inventory.select(it.profileId) }
    return ProfileReviewResult.Available(profiles.sortedBy { it.profileId }, saved)
}

private suspend fun persistProfileChoice(
    gateway: CloudBackupGateway,
    binding: PrivateCursorRemoteInventory,
    available: ProfileReviewResult.Available,
    selected: PrivateCursorScope,
    store: PrivateCursorInstallationProfiles
): Boolean = withContext(Dispatchers.IO) {
    gateway.isCurrent(binding.session) &&
        store.rememberSelection(binding.account, selected, available.profiles.toSet())
}

private sealed interface ProfileReviewResult {
    data object Unavailable : ProfileReviewResult

    data class Available(
        val profiles: List<PrivateCursorScope>,
        val selected: PrivateCursorScope?
    ) : ProfileReviewResult
}

@Composable
private fun ProfileReviewDialog(
    result: ProfileReviewResult,
    enabled: Boolean,
    dismiss: () -> Unit,
    select: (PrivateCursorScope) -> Unit
) {
    val available = result as? ProfileReviewResult.Available
    var pending by remember(available) { mutableStateOf(available?.selected) }
    val confirmable = enabled && pending != null && pending != available?.selected
    val count = available?.profiles?.size
    val countLabel = when (count) {
        null -> stringResource(R.string.backup_profiles_unavailable)
        0 -> stringResource(R.string.backup_profiles_empty)
        else -> stringResource(R.string.backup_profiles_count, count)
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.backup_profiles_title)) },
        text = {
            Column {
                Text(countLabel)
                Text(stringResource(R.string.backup_profiles_read_only))
                if (available != null && available.profiles.isNotEmpty()) {
                    ProfilePickerRows(available.profiles, pending, enabled) { pending = it }
                }
            }
        },
        confirmButton = {
            if (available != null && available.profiles.isNotEmpty()) {
                TextButton(enabled = confirmable, onClick = { pending?.let(select) }) {
                    Text(stringResource(R.string.backup_profiles_confirm))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}

@Composable
private fun ProfilePickerRows(
    profiles: List<PrivateCursorScope>,
    pending: PrivateCursorScope?,
    enabled: Boolean,
    select: (PrivateCursorScope) -> Unit
) {
    LazyColumn(Modifier.heightIn(max = 220.dp)) {
        itemsIndexed(
            items = profiles,
            key = { _, profile -> profile.profileId.toString() }
        ) { index, profile ->
            TextButton(
                onClick = { select(profile) },
                enabled = enabled,
                modifier = Modifier.semantics { selected = profile == pending }
            ) {
                Text(stringResource(R.string.backup_profiles_choose, index + 1))
            }
        }
    }
}
