package com.alroy.pointify

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import java.io.IOException
import kotlinx.coroutines.launch
import org.json.JSONException

private sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object Current : UpdateState
    data object Failed : UpdateState
    data class Available(val version: StableReleaseVersion) : UpdateState
}

@Composable
internal fun AppUpdateControls() {
    val context = LocalContext.current
    val installed = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    val current = StableReleaseVersion.parse(installed)
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<UpdateState>(UpdateState.Idle) }
    var browserFailed by remember { mutableStateOf(false) }

    Text(
        stringResource(R.string.updates_current, installed),
        style = MaterialTheme.typography.bodySmall
    )
    if (context.packageName != "com.alroy.pointify" || current == null) {
        TextButton(onClick = {
            browserFailed = !openRelease(context, AppUpdateChecker.previewUrl)
        }) {
            Text(stringResource(R.string.updates_preview))
        }
    } else {
        OutlinedButton(
            enabled = state != UpdateState.Checking,
            onClick = {
                state = UpdateState.Checking
                scope.launch { state = checkUpdate(current) }
            }
        ) {
            Text(
                stringResource(
                    if (state == UpdateState.Checking) R.string.updates_checking
                    else R.string.updates_check
                )
            )
        }
        UpdateResult(state) { version ->
            browserFailed = !openRelease(context, AppUpdateChecker.releaseUrl(version))
        }
    }
    if (browserFailed) Text(stringResource(R.string.updates_browser_failed))
}

private suspend fun checkUpdate(current: StableReleaseVersion): UpdateState = try {
    val latest = AppUpdateChecker.latest()
    if (latest > current) UpdateState.Available(latest) else UpdateState.Current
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
