package com.alroy.pointify

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.notifications.BackupRestoreNotice
import com.alroy.pointify.notifications.PointifyNoticeDispatcher

@Composable
internal fun StudioBackupAlertSetting(canStart: () -> Boolean) {
    val context = LocalContext.current
    var checked by remember(context) { mutableStateOf(BackupRestoreNotice.enabled(context)) }
    var awaitingPermission by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (awaitingPermission) {
            checked = it && PointifyNoticeDispatcher.granted(context)
            BackupRestoreNotice.setEnabled(context, checked)
        }
        awaitingPermission = false
    }
    ToggleRow(
        title = stringResource(R.string.backup_notice_option),
        subtitle = stringResource(R.string.backup_notice_description),
        checked = checked
    ) { enabled ->
        if (canStart()) {
            if (!enabled || PointifyNoticeDispatcher.granted(context)) {
                awaitingPermission = false
                checked = enabled
                BackupRestoreNotice.setEnabled(context, enabled)
            } else if (!awaitingPermission) {
                awaitingPermission = true
                request.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
