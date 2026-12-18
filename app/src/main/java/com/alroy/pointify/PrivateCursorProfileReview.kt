package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Explicit server read only. Existing backups remain compatible and are not rewritten. */
@Composable
internal fun PrivateCursorProfileReview(
    gateway: CloudBackupGateway,
    executor: BackupActionRunner,
    canStart: () -> Boolean
) {
    val session by gateway.session.collectAsStateWithLifecycle()
    val candidate = session?.let(gateway::privateCursorBinding) ?: return
    var count by remember(gateway, candidate.session) { mutableStateOf<Int?>(null) }
    OutlinedButton(enabled = canStart(), onClick = {
        count = null
        executor.run(R.string.backup_profiles_unavailable) {
            val inventory = PrivateCursorInventory().apply { replaceSession(candidate.account) }
            if (refreshPrivateCursorInventory(gateway, inventory, candidate)) {
                count = inventory.profiles.size
            } else if (gateway.isCurrent(candidate.session)) {
                count = PROFILE_INDEX_UNAVAILABLE
            }
        }
    }) {
        Text(stringResource(R.string.backup_profiles_action))
    }
    count?.takeIf { gateway.isCurrent(candidate.session) }?.let { value ->
        ProfileReviewDialog(value) { count = null }
    }
}

@Composable
private fun ProfileReviewDialog(count: Int, dismiss: () -> Unit) {
    val countLabel = when (count) {
        PROFILE_INDEX_UNAVAILABLE -> stringResource(R.string.backup_profiles_unavailable)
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
            }
        },
        confirmButton = {
            TextButton(onClick = dismiss) { Text(stringResource(android.R.string.ok)) }
        }
    )
}

private const val PROFILE_INDEX_UNAVAILABLE = -1
