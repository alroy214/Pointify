package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
fun OwnPublicationsPanel(controller: OwnPublicationsController, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by controller.state.collectAsState()
    var pending by remember(controller) { mutableStateOf<OwnPublication?>(null) }
    LaunchedEffect(controller) { controller.refresh() }
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row {
            TextButton(onClick = onBack, enabled = !state.busy) { Text(stringResource(R.string.community_back)) }
            TextButton(onClick = controller::refresh, enabled = !state.busy) { Text(stringResource(R.string.community_refresh)) }
        }
        Text(stringResource(R.string.community_my_designs), style = MaterialTheme.typography.headlineMedium)
        if (state.busy) CircularProgressIndicator()
        state.failure?.let {
            Text(stringResource(when(it) {
                CommunityFailure.CONNECTION -> R.string.community_error_connection
                CommunityFailure.ACCESS -> R.string.community_error_access
                CommunityFailure.CAPACITY -> R.string.community_error_capacity
                CommunityFailure.UNKNOWN -> R.string.community_action_failed
            }))
        }
        if (!state.busy && state.failure == null && state.items.isEmpty()) Text(stringResource(R.string.community_no_publications))
        state.items.forEach { item ->
            Card(modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Row(Modifier.padding(16.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(item.title, style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(when(item.status) {
                            PublicationStatus.DRAFT -> R.string.community_status_draft
                            PublicationStatus.PUBLISHED -> R.string.community_status_published
                            PublicationStatus.HIDDEN -> R.string.community_status_hidden
                        }), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                    }
                    if (item.status != PublicationStatus.HIDDEN) TextButton(onClick = { pending = item }) {
                        Text(stringResource(R.string.community_hide_design))
                    }
                }
            }
        }
    }
    pending?.let { item ->
        AlertDialog(onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.community_hide_design)) },
            text = { Text(stringResource(R.string.community_hide_confirmation)) },
            confirmButton = { TextButton(onClick = { pending = null; controller.hide(item.id) }) {
                Text(stringResource(R.string.community_hide_design))
            } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(stringResource(R.string.community_cancel)) } })
    }
}
