package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

// This screen emits a request. It does not upload, save, or apply a pointer.
@Composable
fun CommunityPublishForm(
    draft: PublicationDraft,
    onDraftChange: (PublicationDraft) -> Unit,
    onChooseSource: () -> Unit,
    onPublishRequested: (PublicationRequest) -> Unit,
    modifier: Modifier = Modifier,
    submitting: Boolean = false,
) {
    val request = publicationRequest(draft)
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.community_publish_title))
        TextButton(onClick = onChooseSource, enabled = !submitting) {
            Text(draft.source?.title ?: stringResource(R.string.community_choose_design))
        }
        OutlinedTextField(
            value = draft.title,
            onValueChange = { onDraftChange(draft.copy(title = it, confirmedPublic = false)) },
            label = { Text(stringResource(R.string.community_public_title)) },
            singleLine = true,
            enabled = !submitting,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = draft.description,
            onValueChange = { onDraftChange(draft.copy(description = it, confirmedPublic = false)) },
            label = { Text(stringResource(R.string.community_description)) },
            enabled = !submitting,
            modifier = Modifier.fillMaxWidth(),
        )
        CommunityCategory.entries.forEach { category ->
            TextButton(
                onClick = { onDraftChange(draft.copy(category = category, confirmedPublic = false)) },
                enabled = !submitting && draft.category != category,
            ) { Text(stringResource(category.labelResource())) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = draft.confirmedPublic,
                onCheckedChange = { onDraftChange(draft.copy(confirmedPublic = it)) },
                enabled = !submitting,
            )
            Text(stringResource(R.string.community_public_confirmation))
        }
        Button(
            onClick = { request?.let(onPublishRequested) },
            enabled = request != null && !submitting,
        ) { Text(stringResource(R.string.community_publish_title)) }
    }
}
