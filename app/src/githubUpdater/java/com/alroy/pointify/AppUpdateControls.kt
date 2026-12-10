package com.alroy.pointify

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.launch
import org.json.JSONException

@Composable
internal fun AppUpdateControls() {
    val context = LocalContext.current
    if (!AppUpdates.enabled(context)) return
    Panel(stringResource(R.string.updates_title)) {
        UpdateScreen()
    }
}

private enum class CheckStatus { IDLE, CHECKING, FAILED, RATE_LIMITED }

private class UpdateScreenState(context: Context) {
    private val store = AppUpdateStore(context)
    var settings by mutableStateOf(store.settings())
        private set
    var snapshot by mutableStateOf(store.snapshot(settings))
        private set
    var status by mutableStateOf(CheckStatus.IDLE)
        private set

    fun change(context: Context, next: UpdatePreferences) {
        val previous = settings
        val saved = store.save(next)
        settings = saved
        if (!saved.isCurrentSource(previous)) {
            snapshot = store.snapshot(saved)
            status = CheckStatus.IDLE
        }
        if (UpdateNotificationPolicy.shouldClear(previous, saved)) UpdateNotification.clear(context)
        AppUpdateSchedule.refresh(context, saved)
    }

    fun stopLegacyAutomaticChecks(context: Context) {
        if (settings.automatic || settings.notify) {
            change(context, settings.copy(automatic = false, notify = false))
        }
    }

    suspend fun check(context: Context) {
        if (status == CheckStatus.CHECKING) return
        val requested = settings
        status = CheckStatus.CHECKING
        try {
            val result = AppUpdates.check(context, requested)
            if (settings.isCurrentSource(requested)) {
                snapshot = result
                status = CheckStatus.IDLE
            }
        } catch (_: UpdateRateLimited) {
            finishIfCurrent(requested, CheckStatus.RATE_LIMITED)
        } catch (_: IOException) {
            finishIfCurrent(requested, CheckStatus.FAILED)
        } catch (_: JSONException) {
            finishIfCurrent(requested, CheckStatus.FAILED)
        }
    }

    private fun finishIfCurrent(requested: UpdatePreferences, next: CheckStatus) {
        if (settings.isCurrentSource(requested)) status = next
    }
}

@Composable
private fun UpdateScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { UpdateScreenState(context) }
    val installed = remember { AppUpdates.installedName(context) }
    val installedChannel = remember { AppUpdates.installedChannel(context) }
    val canUpdate = AppUpdates.canUpdate(context)
    var input by rememberSaveable(state.settings.customSource) {
        mutableStateOf(state.settings.customSource)
    }
    var browserFailed by remember { mutableStateOf(false) }
    val custom = state.settings.channel == AppReleaseChannel.CUSTOM
    val validUrl = if (custom) CustomUpdateSource.validate(input) else null
    val dirty = custom && validUrl != state.settings.customSource
    val checking = state.status == CheckStatus.CHECKING && !dirty
    LaunchedEffect(state) { state.stopLegacyAutomaticChecks(context) }

    InstalledVersionHeading(installed, installedChannel)
    MiniDivider()
    Text(stringResource(R.string.updates_channel))
    ChannelControls(state.settings.channel) {
        browserFailed = false
        state.change(context, state.settings.copy(channel = it))
    }
    if (custom) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text(stringResource(R.string.updates_custom_url)) },
            singleLine = true,
            isError = input.isNotBlank() && validUrl == null,
            modifier = Modifier.fillMaxWidth().testTag("update-source-url")
        )
    }
    OutlinedButton(
        enabled = !checking && (!custom || validUrl != null),
        onClick = {
            browserFailed = false
            if (custom && validUrl != null && dirty) {
                state.change(context, state.settings.copy(customSource = validUrl))
            }
            scope.launch { state.check(context) }
        },
        modifier = Modifier.fillMaxWidth().testTag("update-check")
    ) {
        Text(stringResource(if (checking) R.string.updates_checking else R.string.updates_check))
    }
    if (!dirty) {
        UpdateSummary(state, installed, canUpdate) { url ->
            browserFailed = !openRelease(context, url)
        }
    }
    UpdateFeedback(canUpdate, browserFailed)
}

@Composable
private fun InstalledVersionHeading(installed: String, installedChannel: Int) {
    Text(
        stringResource(
            R.string.updates_installed_version_channel,
            installed,
            stringResource(installedChannel)
        ),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.testTag("update-installed-version")
    )
}

@Composable
private fun UpdateFeedback(canUpdate: Boolean, browserFailed: Boolean) {
    if (!canUpdate) {
        Text(
            stringResource(R.string.updates_pr_isolation),
            style = MaterialTheme.typography.bodySmall
        )
    }
    if (browserFailed) Text(stringResource(R.string.updates_browser_failed))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChannelControls(channel: AppReleaseChannel, select: (AppReleaseChannel) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AppReleaseChannel.entries.forEach { choice ->
            val label = when (choice) {
                AppReleaseChannel.STABLE -> R.string.updates_stable_channel
                AppReleaseChannel.PREVIEW -> R.string.updates_main_preview_channel
                AppReleaseChannel.CUSTOM -> R.string.updates_custom_channel
            }
            FilterChip(
                selected = choice == channel,
                onClick = { select(choice) },
                label = { Text(stringResource(label)) },
                modifier = Modifier.testTag("update-channel-" + choice.name)
            )
        }
    }
}

@Composable
private fun UpdateSummary(
    state: UpdateScreenState,
    installed: String,
    canUpdate: Boolean,
    open: (String) -> Unit
) {
    when (state.status) {
        CheckStatus.CHECKING -> Unit
        CheckStatus.FAILED -> Text(stringResource(R.string.updates_failed))
        CheckStatus.RATE_LIMITED -> Text(stringResource(R.string.updates_rate_limited))
        CheckStatus.IDLE -> state.snapshot?.let { snapshot ->
            ReleaseSummary(
                snapshot.releases.firstOrNull(),
                state.settings.channel,
                installed,
                canUpdate,
                open
            )
        }
    }
}

@Composable
private fun ReleaseSummary(
    latest: AppRelease?,
    channel: AppReleaseChannel,
    installed: String,
    canUpdate: Boolean,
    open: (String) -> Unit
) {
    if (latest == null) {
        Text(stringResource(R.string.updates_no_eligible))
        return
    }
    val current = StableReleaseVersion.parse(installed)
    val result = when {
        !canUpdate || current == null || latest.version > current ->
            R.string.updates_channel_latest
        latest.version == current -> R.string.updates_latest_with_version
        else -> R.string.updates_installed_newer_with_version
    }
    Text(
        stringResource(result, latest.version.toString()),
        style = MaterialTheme.typography.bodySmall
    )
    if (canUpdate && current != null && latest.version > current) {
        if (channel == AppReleaseChannel.CUSTOM) {
            Text(
                stringResource(R.string.updates_custom_download_hint),
                style = MaterialTheme.typography.bodySmall
            )
        }
        MiniDivider()
        Button(
            onClick = { open(latest.downloadUrl(channel)) },
            modifier = Modifier.fillMaxWidth().testTag("update-install")
        ) { Text(stringResource(R.string.updates_download)) }
    }
}

private fun openRelease(context: Context, url: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    true
} catch (_: ActivityNotFoundException) {
    false
}
