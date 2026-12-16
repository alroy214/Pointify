package com.alroy.pointify

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.engine.AdaptiveScalingService

@Composable
internal fun StudioSettingsScreen(
    state: StudioState,
    anchor: (DetailAnchor) -> Modifier,
    setRemouse: (Boolean) -> Unit,
    canRestore: Boolean,
    restoreSupported: Boolean,
    restore: () -> Unit,
    changeAppearance: ((StudioState) -> StudioState) -> Unit,
    showAbout: () -> Unit,
    resetSettings: () -> Unit,
    factoryReset: () -> Unit,
    backupPanel: @Composable (Modifier) -> Unit
) {
    Text(
        stringResource(R.string.ui_settings),
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.SemiBold
    )
    Panel(
        stringResource(R.string.ui_pointer_behavior),
        modifier = anchor(DetailAnchor.ScalingSettings)
    ) {
        OriginalPointerAction(canRestore, restoreSupported, restore)
        MiniDivider()
        ToggleRow(
            stringResource(R.string.ui_remouse_on_boot),
            stringResource(R.string.ui_reapply_the_last_pointer_after_restart),
            state.remouseOnBoot
        ) { enabled ->
            setRemouse(enabled)
        }
        if (AdaptiveScalingService.isSupported()) {
            MiniDivider()
            ToggleRow(
                stringResource(R.string.adaptive_scaling_title),
                stringResource(R.string.adaptive_scaling_description),
                state.adaptiveScalingEnabled
            ) { enabled ->
                changeAppearance { it.copy(adaptiveScalingEnabled = enabled) }
            }
            if (state.adaptiveScalingEnabled) ScalingNotificationPermission()
        }
        MiniDivider()
        AnimationNotificationControl()
    }
    if (AdaptiveScalingService.isSupported()) {
        ConnectedDisplayScales(state, changeAppearance)
    }
    Text(
        stringResource(R.string.ui_app_appearance),
        modifier = anchor(DetailAnchor.Appearance),
        style = MaterialTheme.typography.titleLarge
    )
    AppLanguageRow()
    AppearanceControls(state, changeAppearance)
    AppUpdateControls()
    SettingsAboutPanel(anchor(DetailAnchor.About), showAbout)
    backupPanel(anchor(DetailAnchor.Backup))
    SettingsResetPanel(resetSettings, factoryReset)
}

@Composable
private fun OriginalPointerAction(enabled: Boolean, supported: Boolean, restore: () -> Unit) {
    FilledTonalButton(
        onClick = restore,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().testTag("restore-original-pointer")
    ) {
        Text(stringResource(R.string.ui_restore_system_pointer_3455a13e))
    }
    if (!supported) {
        Text(
            stringResource(R.string.restore_original_pointer_unavailable),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
private fun ScalingNotificationPermission() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    val permission = Manifest.permission.POST_NOTIFICATIONS
    var granted by rememberPermissionOnResume {
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
    }
    if (!granted) {
        OutlinedButton(onClick = { request.launch(permission) }) {
            Text(stringResource(R.string.adaptive_scaling_allow_notification))
        }
    }
}

/** Refresh the permission state when returning from Android Settings. */
@Composable
internal fun rememberPermissionOnResume(checkPermission: () -> Boolean): MutableState<Boolean> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentCheck by rememberUpdatedState(checkPermission)
    val granted = remember(lifecycle) { mutableStateOf(checkPermission()) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) granted.value = currentCheck()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return granted
}

@Composable
private fun SettingsResetPanel(resetSettings: () -> Unit, factoryReset: () -> Unit) {
    Column(Modifier.fillMaxWidth().testTag("studio-detail-end")) {
        Panel(stringResource(R.string.ui_reset)) {
            SectionLink(
                stringResource(R.string.ui_reset_settings),
                stringResource(R.string.ui_restore_preferences_and_appearance_keep_designs),
                resetSettings,
                icon = StudioGlyph.Reset
            )
            MiniDivider()
            SectionLink(
                stringResource(R.string.ui_factory_reset),
                stringResource(R.string.ui_delete_pointify_data_and_restore_defaults),
                factoryReset,
                icon = StudioGlyph.ShieldAlert
            )
        }
    }
}

@Composable
private fun SettingsAboutPanel(modifier: Modifier, showAbout: () -> Unit) {
    Panel(stringResource(R.string.ui_about), modifier = modifier) {
        SectionLink(
            stringResource(R.string.ui_compatibility_credits),
            stringResource(R.string.ui_version_supported_devices_and_developer),
            showAbout,
            icon = StudioGlyph.Info
        )
        MiniDivider()
        Text(stringResource(R.string.ui_privacy), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(
                R.string.settings_privacy_summary
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
