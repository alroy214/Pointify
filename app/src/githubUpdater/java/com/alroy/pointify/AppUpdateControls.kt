package com.alroy.pointify

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch
import org.json.JSONException

private const val RELEASE_DATE_CHARS = 10

@Composable
internal fun AppUpdateControls() {
    val context = LocalContext.current
    if (!AppUpdates.enabled(context)) return
    var opened by rememberSaveable { mutableStateOf(false) }
    SectionLink(
        stringResource(R.string.updates_title),
        stringResource(R.string.updates_settings_hint),
        { opened = true },
        icon = StudioGlyph.Info
    )
    if (opened) {
        Dialog(
            onDismissRequest = { opened = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth().fillMaxHeight(),
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    Modifier.verticalScroll(
                        rememberScrollState()
                    ).padding(StudioDimensions.PanelPadding),
                    verticalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)
                ) {
                    TextButton(onClick = { opened = false }) {
                        Text(stringResource(R.string.updates_back))
                    }
                    Text(
                        stringResource(R.string.updates_title),
                        style = MaterialTheme.typography.headlineMedium
                    )
                    UpdateScreen()
                }
            }
        }
    }
}

private enum class CheckStatus { IDLE, CHECKING, FAILED, RATE_LIMITED }

private class UpdateScreenState(context: Context) {
    private val store = AppUpdateStore(context)
    var settings by mutableStateOf(
        store.settings().let {
            if (!AppUpdates.canUpdate(context) && it.channel == AppReleaseChannel.CUSTOM) {
                it.copy(channel = AppReleaseChannel.STABLE)
            } else {
                it
            }
        }
    )
        private set
    var snapshot by mutableStateOf(store.snapshot(settings))
        private set
    var status by mutableStateOf(CheckStatus.IDLE)
        private set
    var scheduleFailed by mutableStateOf(false)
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
        scheduleFailed = !AppUpdateSchedule.refresh(context, saved)
    }

    fun finishNotificationPermission(
        context: Context,
        requested: UpdatePreferences?,
        granted: Boolean
    ) {
        val current = store.settings()
        val next = UpdateNotificationPolicy.afterPermission(requested, current, granted) ?: return
        change(context, next)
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
    val canUpdate = AppUpdates.canUpdate(context)
    var browserFailed by remember { mutableStateOf(false) }
    val open: (String) -> Unit = { url -> browserFailed = !openRelease(context, url) }
    Text(stringResource(R.string.updates_current, installed))
    if (!canUpdate) {
        Text(stringResource(R.string.updates_pr_isolation))
        TextButton(onClick = { open(AppUpdateChecker.PREVIEW_URL) }) {
            Text(stringResource(R.string.updates_preview))
        }
    }
    Panel(stringResource(R.string.updates_title)) {
        UpdateSummary(state, StableReleaseVersion.parse(installed), canUpdate, open)
        OutlinedButton(
            enabled = state.status != CheckStatus.CHECKING &&
                (
                    state.settings.channel != AppReleaseChannel.CUSTOM ||
                        CustomUpdateSource.validate(state.settings.customSource) != null
                    ),
            onClick = { scope.launch { state.check(context) } },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                stringResource(
                    if (state.status ==
                        CheckStatus.CHECKING
                    ) {
                        R.string.updates_checking
                    } else {
                        R.string.updates_check
                    }
                )
            )
        }
    }
    Panel(stringResource(R.string.updates_channel)) {
        ChannelControls(state.settings.channel, state.status != CheckStatus.CHECKING, canUpdate) {
            state.change(context, state.settings.copy(channel = it))
        }
        if (canUpdate && state.settings.channel == AppReleaseChannel.CUSTOM) {
            CustomSourceControls(state)
        }
    }
    if (canUpdate) {
        Panel(stringResource(R.string.updates_automatic_title)) {
            AutomaticControls(state)
        }
    }
    val releases = state.snapshot?.releases.orEmpty()
    if (releases.isNotEmpty()) {
        Panel(stringResource(R.string.updates_history)) {
            ReleaseHistory(releases, state.settings.channel, open)
        }
    }
    if (browserFailed) Text(stringResource(R.string.updates_browser_failed))
}

@Composable
private fun ChannelControls(
    channel: AppReleaseChannel,
    enabled: Boolean,
    allowCustom: Boolean,
    select: (AppReleaseChannel) -> Unit
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AppReleaseChannel.entries.filter { allowCustom || it != AppReleaseChannel.CUSTOM }
            .forEach { choice ->
                val label = when (choice) {
                    AppReleaseChannel.STABLE -> R.string.updates_stable_channel
                    AppReleaseChannel.PREVIEW -> R.string.updates_main_preview_channel
                    AppReleaseChannel.CUSTOM -> R.string.updates_custom_channel
                }
                FilterChip(
                    selected = choice == channel,
                    enabled = enabled,
                    onClick = { select(choice) },
                    label = { Text(stringResource(label)) }
                )
            }
    }
    Text(
        stringResource(
            when (channel) {
                AppReleaseChannel.STABLE -> R.string.updates_stable_hint
                AppReleaseChannel.PREVIEW -> R.string.updates_main_preview_hint
                AppReleaseChannel.CUSTOM -> R.string.updates_custom_hint
            }
        ),
        style = MaterialTheme.typography.bodySmall
    )
}

@Composable
private fun CustomSourceControls(state: UpdateScreenState) {
    val context = LocalContext.current
    val saved = state.settings.customSource
    var input by rememberSaveable(saved) { mutableStateOf(saved) }
    val valid = CustomUpdateSource.validate(input)
    val enabled = state.status != CheckStatus.CHECKING
    OutlinedTextField(
        value = input,
        onValueChange = { input = it },
        enabled = enabled,
        label = { Text(stringResource(R.string.updates_custom_url)) },
        singleLine = true,
        isError = input.isNotBlank() && valid == null,
        modifier = Modifier.fillMaxWidth()
    )
    Button(
        enabled = enabled && valid != null && valid != saved,
        onClick = {
            valid?.let { state.change(context, state.settings.copy(customSource = it)) }
        }
    ) {
        Text(stringResource(R.string.updates_custom_save))
    }
    if (saved.isNotBlank()) {
        TextButton(
            enabled = enabled,
            onClick = { state.change(context, state.settings.copy(customSource = "")) }
        ) {
            Text(stringResource(R.string.updates_custom_clear))
        }
    }
    Text(
        stringResource(R.string.updates_custom_warning),
        style = MaterialTheme.typography.bodySmall
    )
}

@Composable
private fun AutomaticControls(state: UpdateScreenState) {
    val context = LocalContext.current
    val settings = state.settings
    var permissionRequest by remember { mutableStateOf<UpdatePreferences?>(null) }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val requested = permissionRequest
            permissionRequest = null
            state.finishNotificationPermission(context, requested, granted)
        }
    ToggleRow(
        stringResource(R.string.updates_automatic),
        stringResource(R.string.updates_automatic_hint),
        settings.automatic
    ) { state.change(context, settings.copy(automatic = it)) }
    if (settings.automatic) {
        FrequencyControls(settings.frequency) {
            state.change(context, settings.copy(frequency = it))
        }
        ToggleRow(
            stringResource(R.string.updates_wifi),
            stringResource(R.string.updates_wifi_hint),
            settings.wifiOnly
        ) { state.change(context, settings.copy(wifiOnly = it)) }
        ToggleRow(
            stringResource(R.string.updates_notify),
            stringResource(R.string.updates_notify_hint),
            settings.notify
        ) { checked ->
            if (checked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                if (permissionRequest == null) {
                    permissionRequest = settings
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            } else {
                state.change(context, settings.copy(notify = checked))
            }
        }
    }
    if (state.scheduleFailed) Text(stringResource(R.string.updates_schedule_failed))
}

@Composable
private fun FrequencyControls(frequency: UpdateFrequency, select: (UpdateFrequency) -> Unit) {
    Text(stringResource(R.string.updates_frequency))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        UpdateFrequency.entries.forEach { choice ->
            FilterChip(
                selected = choice == frequency,
                onClick = { select(choice) },
                label = {
                    Text(
                        stringResource(
                            if (choice ==
                                UpdateFrequency.DAILY
                            ) {
                                R.string.updates_daily
                            } else {
                                R.string.updates_weekly
                            }
                        )
                    )
                }
            )
        }
    }
}

@Composable
private fun UpdateSummary(
    state: UpdateScreenState,
    current: StableReleaseVersion?,
    canUpdate: Boolean,
    open: (String) -> Unit
) {
    val snapshot = state.snapshot
    val latest = snapshot?.releases?.firstOrNull()
    when (state.status) {
        CheckStatus.CHECKING -> Text(stringResource(R.string.updates_checking))
        CheckStatus.FAILED -> Text(stringResource(R.string.updates_failed))
        CheckStatus.RATE_LIMITED -> Text(stringResource(R.string.updates_rate_limited))
        CheckStatus.IDLE -> Unit
    }
    if (snapshot != null) {
        Text(
            stringResource(
                R.string.updates_last_check,
                DateFormat.getDateTimeInstance().format(Date(snapshot.checkedAt))
            ),
            style = MaterialTheme.typography.bodySmall
        )
        if (latest == null) {
            Text(stringResource(R.string.updates_no_eligible))
        } else {
            LatestRelease(latest, state.settings.channel, current, canUpdate, open)
        }
    } else {
        Text(stringResource(R.string.updates_never_checked))
    }
}

@Composable
private fun LatestRelease(
    release: AppRelease,
    channel: AppReleaseChannel,
    current: StableReleaseVersion?,
    canUpdate: Boolean,
    open: (String) -> Unit
) {
    val newer = current != null && release.version > current
    Text(
        stringResource(
            if (canUpdate && newer) R.string.updates_available else R.string.updates_channel_latest,
            release.version.toString()
        ),
        style = MaterialTheme.typography.titleLarge
    )
    if (canUpdate && !newer && current != null) Text(stringResource(R.string.updates_latest))
    if (canUpdate && newer) {
        Button(
            onClick = { open(release.downloadUrl(channel)) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.updates_download))
        }
        Text(
            stringResource(
                if (channel == AppReleaseChannel.CUSTOM) {
                    R.string.updates_custom_download_hint
                } else {
                    R.string.updates_download_hint
                }
            ),
            style = MaterialTheme.typography.bodySmall
        )
    }
    ReleaseDetails(release, channel, open)
}

@Composable
private fun ReleaseDetails(
    release: AppRelease,
    channel: AppReleaseChannel,
    open: (String) -> Unit
) {
    val context = LocalContext.current
    var expanded by remember(release.version, channel) { mutableStateOf(false) }
    if (release.title.isNotBlank()) Text(release.title)
    if (release.published.isNotBlank()) {
        Text(
            stringResource(R.string.updates_published, release.published.take(RELEASE_DATE_CHARS)),
            style = MaterialTheme.typography.bodySmall
        )
    }
    Text(
        stringResource(R.string.updates_size, Formatter.formatFileSize(context, release.bytes)),
        style = MaterialTheme.typography.bodySmall
    )
    Text(stringResource(R.string.updates_whats_new), style = MaterialTheme.typography.titleMedium)
    Text(
        release.notes.ifBlank { stringResource(R.string.updates_no_notes) },
        maxLines = if (expanded) Int.MAX_VALUE else 6
    )
    TextButton(onClick = { expanded = !expanded }) {
        Text(stringResource(if (expanded) R.string.updates_less else R.string.updates_full_notes))
    }
    TextButton(onClick = { open(release.releaseUrl(channel)) }) {
        Text(stringResource(R.string.updates_open_release))
    }
}

@Composable
private fun ReleaseHistory(
    releases: List<AppRelease>,
    channel: AppReleaseChannel,
    open: (String) -> Unit
) {
    var selected by remember(channel) { mutableStateOf<StableReleaseVersion?>(null) }
    releases.forEach { release ->
        TextButton(onClick = {
            selected = if (selected ==
                release.version
            ) {
                null
            } else {
                release.version
            }
        }) {
            Text(release.version.toString())
        }
        if (selected == release.version) ReleaseDetails(release, channel, open)
    }
}

private fun openRelease(context: Context, url: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    true
} catch (_: ActivityNotFoundException) {
    false
}
