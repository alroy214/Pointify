package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.designer.CommunityExpertRecipe
import com.alroy.pointify.designer.ExpertLocalName
import com.alroy.pointify.designer.expertLocalName

@Composable
internal fun ExpertStudioNameDialog(
    request: CommunityExpertRecipe,
    onCancel: () -> Unit,
    onConfirm: (name: ExpertLocalName, onLocalComplete: () -> Unit) -> Unit
) {
    val fallback = stringResource(R.string.expert_local_name_fallback)
    val suggestion = request.localSource?.localNameHint
    var name by remember(request) { mutableStateOf("") }
    var saving by remember(request) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!saving) onCancel() },
        title = { Text(stringResource(R.string.editor_share_to_community)) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(PointerLimits.MAX_NAME_LENGTH) },
                    enabled = !saving,
                    singleLine = true,
                    label = { Text(stringResource(R.string.expert_local_name_optional)) },
                    placeholder = { Text(suggestion ?: fallback) },
                    modifier = Modifier.testTag("expert-local-name")
                )
                Text(stringResource(R.string.expert_local_name_notice))
            }
        },
        confirmButton = {
            TextButton(
                enabled = !saving,
                onClick = {
                    saving = true
                    onConfirm(expertLocalName(name, suggestion, fallback)) { saving = false }
                }
            ) { Text(stringResource(R.string.editor_share_to_community)) }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onCancel) {
                Text(stringResource(android.R.string.cancel))
            }
        }
    )
}
