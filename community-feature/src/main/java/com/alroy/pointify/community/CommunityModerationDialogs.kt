package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

@Composable
fun CommunityModerationDialogs(
    controller: CommunityModerationController,
    preview: (@Composable (GalleryDesign, Modifier) -> Unit)? = null,
) {
    val state by controller.state.collectAsState()
    when {
        state.busy -> AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text(stringResource(R.string.community_transfer_working)) },
            text = { CircularProgressIndicator() },
            confirmButton = {},
        )
        state.failure != null -> AlertDialog(
            onDismissRequest = controller::dismiss,
            text = { Text(stringResource(R.string.community_action_failed)) },
            confirmButton = { TextButton(onClick = controller::dismiss) {
                Text(stringResource(R.string.community_cancel))
            } },
        )
        state.reportSent -> AlertDialog(
            onDismissRequest = controller::dismiss,
            text = { Text(stringResource(R.string.community_report_sent)) },
            confirmButton = { TextButton(onClick = controller::dismiss) {
                Text(stringResource(R.string.community_close))
            } },
        )
        state.report != null -> ReportDialog(requireNotNull(state.report), controller)
        state.creator != null -> AlertDialog(
            onDismissRequest = controller::dismiss,
            title = { Text(stringResource(R.string.community_view_creator)) },
            text = {
                CommunityCreatorProfile(requireNotNull(state.creator), state.ignored,
                    state.canIgnore, controller::setIgnored, preview = preview)
            },
            confirmButton = { TextButton(onClick = controller::dismiss) {
                Text(stringResource(R.string.community_close))
            } },
        )
    }
}

@Composable
private fun ReportDialog(target: ReportTarget, controller: CommunityModerationController) {
    var reason by remember(target) { mutableStateOf<ReportReason?>(null) }
    var details by remember(target) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = controller::dismiss,
        title = { Text(stringResource(if (target.authorId == null) R.string.community_report_design
            else R.string.community_report_comment)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.community_choose_report_reason))
                ReportReason.entries.filter {
                    target.authorId == null || it != ReportReason.UNSAFE_DESIGN
                }.forEach { option ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = reason == option, onClick = { reason = option })
                        TextButton(onClick = { reason = option }) {
                            Text(stringResource(option.label()))
                        }
                    }
                }
                OutlinedTextField(details, { if (it.length <= 280) details = it },
                    label = { Text(stringResource(R.string.community_report_details)) },
                    modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.community_report_notice))
            }
        },
        confirmButton = { TextButton(
            onClick = { reason?.let { controller.submitReport(it, details) } },
            enabled = reason != null,
        ) { Text(stringResource(R.string.community_send_report)) } },
        dismissButton = { TextButton(onClick = controller::dismiss) {
            Text(stringResource(R.string.community_cancel))
        } },
    )
}

private fun ReportReason.label(): Int = when (this) {
    ReportReason.SPAM -> R.string.community_report_spam
    ReportReason.ABUSE -> R.string.community_report_abuse
    ReportReason.COPYRIGHT -> R.string.community_report_copyright
    ReportReason.UNSAFE_DESIGN -> R.string.community_report_unsafe
    ReportReason.OTHER -> R.string.community_category_other
}
