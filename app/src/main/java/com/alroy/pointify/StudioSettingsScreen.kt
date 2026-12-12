package com.alroy.pointify
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.engine.AdaptiveScalingService

@Composable
internal fun StudioSettingsScreen(
    state: StudioState,
    anchor: (DetailAnchor) -> Modifier,
    setRemouse: (Boolean) -> Unit,
    canRestore: Boolean,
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
    Panel(stringResource(R.string.ui_pointer_behavior), reset = { setRemouse(false) }) {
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
        }
        MiniDivider()
        OutlinedButton(
            onClick = restore,
            enabled = canRestore,
            modifier = Modifier.fillMaxWidth()
        ) {
            ActionGlyph(StudioGlyph.Reset)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.ui_restore_system_pointer_3455a13e))
        }
    }
    if (AdaptiveScalingService.isSupported()) {
        ConnectedDisplayScales(state, changeAppearance)
    }
    Text(
        stringResource(R.string.ui_app_appearance),
        modifier = anchor(DetailAnchor.Appearance),
        style = MaterialTheme.typography.titleLarge
    )
    AppearanceControls(state, changeAppearance)
    AppUpdateControls()
    SettingsAboutPanel(anchor(DetailAnchor.About), showAbout)
    backupPanel(anchor(DetailAnchor.Backup))
    SettingsResetPanel(resetSettings, factoryReset)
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
