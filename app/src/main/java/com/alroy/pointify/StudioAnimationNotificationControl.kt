package com.alroy.pointify

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.notifications.openAnimationNotificationSettings

@Composable
internal fun AnimationNotificationControl(controlTag: String = "animation-notification-settings") {
    val context = LocalContext.current
    var unableToOpen by remember { mutableStateOf(false) }
    OutlinedButton(
        onClick = { unableToOpen = !openAnimationNotificationSettings(context) },
        modifier = Modifier.fillMaxWidth().testTag(controlTag)
    ) {
        Text(stringResource(R.string.animation_notification_settings))
    }
    Text(
        stringResource(
            if (unableToOpen) {
                R.string.animation_notification_settings_unavailable
            } else {
                R.string.animation_notification_settings_hint
            }
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium
    )
}
