package com.alroy.pointify

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.res.stringResource

internal val LocalImportedGifTrial = compositionLocalOf<(suspend (ByteArray) -> Boolean)?> { null }

@Composable
internal fun ImportedGifTrialConfirmation(dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.gif_import_trial_title)) },
        text = { Text(stringResource(R.string.gif_import_trial_description)) },
        confirmButton = {
            TextButton(onClick = confirm) {
                Text(stringResource(R.string.gif_import_trial_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}
