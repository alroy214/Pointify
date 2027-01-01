package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

val LocalCommunityModerationDialogsEnabled = compositionLocalOf { true }

@Composable
fun CommunityModerationDialogs(
    controller: CommunityModerationController,
    preview: (@Composable (GalleryDesign, Modifier) -> Unit)? = null,
    detailFavorite: (@Composable (GalleryDesign) -> Unit)? = null,
    detailShare: (@Composable (GalleryDesign) -> Unit)? = null,
) {
    if (!LocalCommunityModerationDialogsEnabled.current) return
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
        state.reportReceipt != null -> ReportReceiptDialog(
            requireNotNull(state.reportReceipt),
            controller
        )
        state.reportSent -> AlertDialog(
            onDismissRequest = controller::dismiss,
            text = { Text(stringResource(R.string.community_report_sent)) },
            confirmButton = { TextButton(onClick = controller::dismiss) {
                Text(stringResource(R.string.community_close))
            } },
        )
        state.hiddenCreators != null -> HiddenCreatorsDialog(
            requireNotNull(state.hiddenCreators), controller,
        )
        state.report != null -> ReportDialog(requireNotNull(state.report), controller)
        state.creator != null -> CommunityCreatorCreations(state, controller, preview, detailFavorite, detailShare)
    }
}

@Composable
private fun ReportReceiptDialog(receipt: ReportReceipt, controller: CommunityModerationController) {
    val label = when (receipt) {
        ReportReceipt.COMPLETED -> R.string.community_report_received
        ReportReceipt.SAVED_PENDING -> R.string.community_report_saved_pending
        ReportReceipt.EXISTING -> R.string.community_report_existing
        ReportReceipt.WAITING, ReportReceipt.UNKNOWN -> R.string.community_report_waiting
        ReportReceipt.RETRY -> R.string.community_report_retry_later
        ReportReceipt.MISSING -> R.string.community_report_missing
        ReportReceipt.REJECTED -> R.string.community_report_rejected
    }
    val recover = receipt in setOf(
        ReportReceipt.WAITING,
        ReportReceipt.UNKNOWN,
        ReportReceipt.SAVED_PENDING,
        ReportReceipt.RETRY
    )
    AlertDialog(
        onDismissRequest = controller::dismiss,
        text = { Text(stringResource(label)) },
        confirmButton = {
            if (recover) {
                TextButton(onClick = controller::recoverReportReceipt) {
                    Text(stringResource(if (receipt == ReportReceipt.RETRY) {
                        R.string.community_retry
                    } else {
                        R.string.community_report_recover
                    }))
                }
            } else {
                TextButton(onClick = controller::dismiss) {
                    Text(stringResource(R.string.community_close))
                }
            }
        },
        dismissButton = if (recover) {
            {
                TextButton(onClick = controller::dismiss) {
                    Text(stringResource(R.string.community_close))
                }
            }
        } else null
    )
}

@Composable
private fun ReportDialog(target: ReportTarget, controller: CommunityModerationController) {
    var reason by remember(target) { mutableStateOf<ReportReason?>(null) }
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
                Text(stringResource(R.string.community_report_notice))
            }
        },
        confirmButton = { TextButton(
            onClick = { reason?.let { controller.submitReport(it, "") } },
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

@Composable
private fun HiddenCreatorsDialog(
    creators: List<HiddenCommunityCreator>,
    controller: CommunityModerationController,
) {
    AlertDialog(
        onDismissRequest = controller::dismiss,
        title = { Text(stringResource(R.string.community_hidden_creators)) },
        text = {
            Column(
                Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())
                    .testTag("community-hidden-creators-list"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (creators.isEmpty()) Text(stringResource(R.string.community_hidden_creators_empty))
                creators.forEach { creator ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            creator.displayName ?: stringResource(R.string.community_hidden_creator_unknown),
                            Modifier.weight(1f),
                        )
                        TextButton(onClick = { controller.restoreHiddenCreator(creator.id) }) {
                            Text(stringResource(R.string.community_hidden_creator_restore))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = controller::dismiss) { Text(stringResource(R.string.community_close)) }
        },
    )
}
