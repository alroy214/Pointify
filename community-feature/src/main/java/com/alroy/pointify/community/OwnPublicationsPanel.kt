package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
fun OwnPublicationsPanel(controller: OwnPublicationsController, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.community_back)) }
        OwnPublicationsSection(controller, onPublish = null)
    }
}

@Composable
internal fun OwnPublicationsSection(
    controller: OwnPublicationsController,
    onPublish: (() -> Unit)?,
) {
    val state by controller.state.collectAsState()
    var pending by remember(controller) { mutableStateOf<OwnPublication?>(null) }
    LaunchedEffect(controller) { controller.ensureLoaded() }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.community_my_designs),
                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                onPublish?.takeIf { state.items.isNotEmpty() }?.let {
                    androidx.compose.material3.FilledTonalButton(onClick = it, enabled = !state.busy) {
                        Text(stringResource(R.string.community_publish_title))
                    }
                }
            }
            when {
                state.failure != null -> CommunityStatusCard(
                    stringResource(R.string.community_load_failed),
                    stringResource(R.string.community_action_failed),
                    controller::refresh,
                )
                !state.loaded || (state.busy && state.items.isEmpty()) -> Box(Modifier.fillMaxWidth().height(64.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.large))
                state.items.isEmpty() -> Column(
                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Image(painterResource(R.drawable.ic_community_empty_designs),
                        contentDescription = null, modifier = Modifier.size(84.dp))
                    Text(stringResource(R.string.community_own_empty_title),
                        style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                    Text(stringResource(R.string.community_own_empty_message),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    if (onPublish != null) Button(onClick = onPublish, enabled = !state.busy,
                        modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth()) {
                        Text(stringResource(R.string.community_publish_title))
                    }
                }
            }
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
