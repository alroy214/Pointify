package com.alroy.pointify

import android.Manifest
import android.app.NotificationManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alroy.pointify.notifications.BackgroundWorkKind
import com.alroy.pointify.notifications.BackgroundWorkNoticeChoice
import com.alroy.pointify.notifications.BackgroundWorkNotifications

private data class BackgroundWorkSetting(
    val enabled: Boolean,
    val systemAllowed: Boolean,
    val onChoose: (Boolean) -> Unit
)

private val LocalBackgroundWorkSetting = staticCompositionLocalOf<BackgroundWorkSetting?> { null }

@Composable
internal fun BackgroundWorkNotificationHost(content: @Composable () -> Unit) {
    val context = LocalContext.current
    var choice by remember(context) { mutableStateOf(BackgroundWorkNotifications.choice(context)) }
    val offer by BackgroundWorkNotifications.offerState.collectAsStateWithLifecycle()
    val manager = context.getSystemService(NotificationManager::class.java)
    var allowed by rememberPermissionOnResume { manager.areNotificationsEnabled() }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            allowed = manager.areNotificationsEnabled()
        }
    val choose: (Boolean) -> Unit = { enabled ->
        val request = BackgroundWorkNotifications.choose(context, enabled)
        choice = BackgroundWorkNotifications.choice(context)
        if (request) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    CompositionLocalProvider(
        LocalBackgroundWorkSetting provides BackgroundWorkSetting(
            choice == BackgroundWorkNoticeChoice.ON,
            allowed,
            choose
        ),
        content = content
    )
    if (choice == BackgroundWorkNoticeChoice.NOT_ASKED) {
        offer?.let { BackgroundWorkNotificationOffer(it, choose) }
    }
}

@Composable
internal fun BackgroundWorkNotificationSetting() {
    val setting = LocalBackgroundWorkSetting.current ?: return
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = StudioDimensions.MinTouchTarget)
            .testTag("background-work-notifications")
            .toggleable(
                value = setting.enabled,
                role = Role.Checkbox,
                onValueChange = setting.onChoose
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.work_notices_title))
            Text(
                stringResource(R.string.work_notices_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (setting.enabled && !setting.systemAllowed) {
                Text(
                    stringResource(R.string.work_notices_system_blocked),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Checkbox(checked = setting.enabled, onCheckedChange = null)
    }
}

@Composable
private fun BackgroundWorkNotificationOffer(kind: BackgroundWorkKind, choose: (Boolean) -> Unit) {
    val detail = when (kind) {
        BackgroundWorkKind.UPDATE -> R.string.work_notices_offer_update
        BackgroundWorkKind.DOWNLOAD -> R.string.work_notices_offer_download
        BackgroundWorkKind.ANIMATION -> R.string.work_notices_offer_animation
        BackgroundWorkKind.DISPLAY_SIZE -> R.string.work_notices_offer_display_size
    }
    AlertDialog(
        onDismissRequest = { BackgroundWorkNotifications.dismissOffer(kind) },
        title = { Text(stringResource(R.string.work_notices_question)) },
        text = { Text(stringResource(detail)) },
        confirmButton = {
            TextButton(onClick = { choose(true) }) {
                Text(stringResource(R.string.work_notices_enable))
            }
        },
        dismissButton = {
            TextButton(onClick = { choose(false) }) {
                Text(stringResource(R.string.work_notices_skip))
            }
        }
    )
}
