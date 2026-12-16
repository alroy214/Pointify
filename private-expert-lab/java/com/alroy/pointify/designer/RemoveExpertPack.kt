package com.alroy.pointify.designer

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun RemoveExpertPack(installer: ExpertPackInstaller, removed: () -> Unit) {
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    TextButton(enabled = !busy, onClick = { confirm = true }) {
        Text(stringResource(R.string.expert_lab_remove))
    }
    if (failed) Text(stringResource(R.string.expert_lab_remove_failed))
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.expert_lab_remove)) },
            text = { Text(stringResource(R.string.expert_lab_remove_note)) },
            dismissButton = {
                TextButton(onClick = { confirm = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    busy = true
                    failed = false
                    scope.launch {
                        try {
                            installer.remove()
                            removed()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            busy = false
                        }
                    }
                }) {
                    Text(stringResource(R.string.expert_lab_remove))
                }
            }
        )
    }
}
