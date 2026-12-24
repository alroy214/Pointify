package com.alroy.pointify

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.alroy.pointify.notifications.BackgroundWorkKind
import com.alroy.pointify.notifications.BackgroundWorkNotifications
import java.io.IOException
import kotlinx.coroutines.launch
import org.json.JSONException

@Composable
internal fun AppUpdateControls(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    if (!AppUpdates.enabled(context)) return
    Panel(stringResource(R.string.updates_title), modifier = modifier) {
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

    fun observeSnapshot(): () -> Unit = store.observeSnapshot({ settings }) { result ->
        if (snapshot != result) {
            snapshot = result
            if (status != CheckStatus.CHECKING) status = CheckStatus.IDLE
        }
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
            BackgroundWorkNotifications.offer(context, BackgroundWorkKind.UPDATE)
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
    val canUpdate = AppUpdates.canUpdate(context, state.settings.channel)
    var input by rememberSaveable(state.settings.customSource) {
        mutableStateOf(state.settings.customSource)
    }
    val custom = state.settings.channel == AppReleaseChannel.CUSTOM
    val validUrl = if (custom) CustomUpdateSource.validate(input) else null
    val dirty = custom && validUrl != state.settings.customSource
    val checking = state.status == CheckStatus.CHECKING && !dirty
    DisposableEffect(state) {
        val stop = state.observeSnapshot()
        onDispose(stop)
    }
    LaunchedEffect(state) { state.stopLegacyAutomaticChecks(context) }
    LaunchedEffect(state.settings.sourceRevision) {
        if (canUpdate) safely { AppUpdateDownload(context.applicationContext).discardStale() }
    }

    InstalledVersionHeading(installed, installedChannel)
    MiniDivider()
    Text(stringResource(R.string.updates_channel))
    ChannelControls(state.settings.channel) {
        state.change(context, state.settings.copy(channel = it))
    }
    if (custom) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text(stringResource(R.string.updates_custom_url)) },
            singleLine = true,
            textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
            isError = input.isNotBlank() && validUrl == null,
            modifier = Modifier.fillMaxWidth().testTag("update-source-url")
        )
    }
    OutlinedButton(
        enabled = !checking && (!custom || validUrl != null),
        onClick = {
            if (custom && validUrl != null && dirty) {
                state.change(context, state.settings.copy(customSource = validUrl))
            }
            scope.launch { state.check(context) }
        },
        modifier = Modifier.fillMaxWidth().testTag("update-check")
    ) {
        Text(stringResource(if (checking) R.string.updates_checking else R.string.updates_check))
    }
    ForegroundUpdateCheckbox()
    if (!dirty) {
        UpdateSummary(state, installed, canUpdate)
    }
    UpdateFeedback(canUpdate)
}

@Composable
private fun ForegroundUpdateCheckbox() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(ForegroundUpdateChecks.enabled(context)) }
    val change: (Boolean) -> Unit = { next ->
        ForegroundUpdateChecks.setEnabled(context, next)
        enabled = next
    }
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
            value = enabled,
            role = Role.Checkbox,
            onValueChange = change
        ).testTag("update-auto-check"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Checkbox(checked = enabled, onCheckedChange = null)
        Text(stringResource(R.string.updates_automatic))
    }
}

@Composable
private fun InstalledVersionHeading(installed: String, installedChannel: Int) {
    val version = isolatedUpdateVersion(installed, LocalLayoutDirection.current)
    Text(
        stringResource(
            R.string.updates_installed_version_channel,
            version,
            stringResource(installedChannel)
        ),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.testTag("update-installed-version")
    )
}

@Composable
private fun UpdateFeedback(canUpdate: Boolean) {
    if (!canUpdate) {
        Text(
            stringResource(R.string.updates_pr_isolation),
            style = MaterialTheme.typography.bodySmall
        )
    }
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
private fun UpdateSummary(state: UpdateScreenState, installed: String, canUpdate: Boolean) {
    when (state.status) {
        CheckStatus.CHECKING -> Unit
        CheckStatus.FAILED -> Text(stringResource(R.string.updates_failed))
        CheckStatus.RATE_LIMITED -> Text(stringResource(R.string.updates_rate_limited))
        CheckStatus.IDLE -> state.snapshot?.let { snapshot ->
            ReleaseSummary(
                snapshot.releases.firstOrNull(),
                state.settings,
                installed,
                canUpdate
            )
        }
    }
}

@Composable
private fun ReleaseSummary(
    latest: AppRelease?,
    settings: UpdatePreferences,
    installed: String,
    canUpdate: Boolean
) {
    if (latest == null) {
        Text(stringResource(R.string.updates_no_eligible))
        return
    }
    val context = LocalContext.current
    val current = StableReleaseVersion.parse(installed)
    val comparison = if (context.packageName == PREVIEW_UPDATE_PACKAGE) {
        val code = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        latest.apkVersionCode?.compareTo(code)
    } else {
        current?.let(latest.version::compareTo)
    }
    val result = when {
        !canUpdate || comparison == null || comparison > 0 ->
            R.string.updates_channel_latest
        comparison == 0 -> R.string.updates_latest_with_version
        else -> R.string.updates_installed_newer_with_version
    }
    val version = isolatedUpdateVersion(latest.displayVersion, LocalLayoutDirection.current)
    Text(
        stringResource(result, version),
        style = MaterialTheme.typography.bodySmall
    )
    if (canUpdate && comparison != null && comparison > 0) {
        MiniDivider()
        UpdateDownloadControls(
            UpdateDownloadTarget(settings.sourceRevision, settings.channel, latest)
        )
    }
}

/** Keep version punctuation together without changing the source or installed version name. */
internal fun isolatedUpdateVersion(version: String, direction: LayoutDirection): String =
    if (direction == LayoutDirection.Rtl) "\u2066$version\u2069" else version
