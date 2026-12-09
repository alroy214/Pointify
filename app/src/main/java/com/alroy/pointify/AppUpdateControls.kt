package com.alroy.pointify

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.launch
import org.json.JSONException

private sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object Current : UpdateState
    data object Failed : UpdateState
    data object NoPreview : UpdateState
    data class Available(val version: StableReleaseVersion) : UpdateState
}

@Composable
internal fun AppUpdateControls() {
    val context = LocalContext.current
    val installed = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    val current = StableReleaseVersion.parse(installed)
    var browserFailed by remember { mutableStateOf(false) }

    Text(
        stringResource(R.string.updates_current, installed),
        style = MaterialTheme.typography.bodySmall
    )
    if (context.packageName != "com.alroy.pointify" || current == null) {
        TextButton(onClick = {
            browserFailed = !openRelease(context, AppUpdateChecker.PREVIEW_URL)
        }) {
            Text(stringResource(R.string.updates_preview))
        }
    } else {
        MainUpdateControls(current) { channel, version ->
            browserFailed = !openRelease(context, AppUpdateChecker.releaseUrl(channel, version))
        }
    }
    if (browserFailed) Text(stringResource(R.string.updates_browser_failed))
}

@Composable
private fun MainUpdateControls(
    current: StableReleaseVersion,
    open: (AppReleaseChannel, StableReleaseVersion) -> Unit
) {
    val scope = rememberCoroutineScope()
    var channel by remember { mutableStateOf(AppReleaseChannel.STABLE) }
    var state by remember { mutableStateOf<UpdateState>(UpdateState.Idle) }
    val checking = state == UpdateState.Checking
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AppReleaseChannel.entries.forEach { choice ->
            FilterChip(
                selected = choice == channel,
                enabled = !checking,
                onClick = {
                    channel = choice
                    state = UpdateState.Idle
                },
                label = {
                    Text(
                        stringResource(
                            if (choice == AppReleaseChannel.STABLE) {
                                R.string.updates_stable_channel
                            } else {
                                R.string.updates_main_preview_channel
                            }
                        )
                    )
                }
            )
        }
    }
    if (channel == AppReleaseChannel.PREVIEW) {
        Text(
            stringResource(R.string.updates_main_preview_hint),
            style = MaterialTheme.typography.bodySmall
        )
    }
    OutlinedButton(
        enabled = !checking,
        onClick = {
            state = UpdateState.Checking
            val selected = channel
            scope.launch { state = checkUpdate(current, selected) }
        }
    ) {
        Text(
            stringResource(
                if (checking) R.string.updates_checking else R.string.updates_check
            )
        )
    }
    UpdateResult(state) { version -> open(channel, version) }
}

private suspend fun checkUpdate(
    current: StableReleaseVersion,
    channel: AppReleaseChannel
): UpdateState = try {
    val latest = AppUpdateChecker.latest(channel)
    when {
        latest == null -> UpdateState.NoPreview
        latest > current -> UpdateState.Available(latest)
        else -> UpdateState.Current
    }
} catch (_: IOException) {
    UpdateState.Failed
} catch (_: JSONException) {
    UpdateState.Failed
}

@Composable
private fun UpdateResult(state: UpdateState, open: (StableReleaseVersion) -> Unit) {
    when (state) {
        UpdateState.Idle, UpdateState.Checking -> Unit
        UpdateState.Current -> Text(stringResource(R.string.updates_latest))
        UpdateState.Failed -> Text(stringResource(R.string.updates_failed))
        UpdateState.NoPreview -> Text(stringResource(R.string.updates_no_main_preview))
        is UpdateState.Available -> {
            Text(stringResource(R.string.updates_available, state.version.toString()))
            TextButton(onClick = { open(state.version) }) {
                Text(stringResource(R.string.updates_open_release))
            }
        }
    }
}

private fun openRelease(context: Context, url: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    true
} catch (_: ActivityNotFoundException) {
    false
}
