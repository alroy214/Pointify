package com.alroy.pointify

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.StudioState

@Composable
internal fun StudioSettingsScreen(
    state: StudioState,
    anchor: (String) -> Modifier,
    setRemouse: (Boolean) -> Unit,
    canRestore: Boolean,
    restore: () -> Unit,
    changeAppearance: ((StudioState) -> StudioState) -> Unit,
    showAbout: () -> Unit,
    resetSettings: () -> Unit,
    factoryReset: () -> Unit
) {
    Text("Settings",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.SemiBold)
    Panel("Pointer behavior",reset={setRemouse(false)}) {
        ToggleRow("Remouse on boot","Reapply the last pointer after restart.",state.remouseOnBoot) { enabled ->
            setRemouse(enabled)
        }
        MiniDivider()
        OutlinedButton(onClick=restore,enabled=canRestore,modifier=Modifier.fillMaxWidth()){ActionGlyph(StudioGlyph.Reset); Spacer(Modifier.width(8.dp)); Text("Restore system pointer")}
    }
    Text("App appearance",modifier=anchor("appearance"),style=MaterialTheme.typography.titleLarge)
    AppearanceControls(state, changeAppearance)
    Panel("About",modifier=anchor("about")) {
        SectionLink("Compatibility & credits","Version, supported devices and developer",showAbout, icon = StudioGlyph.Info)
        MiniDivider()
        Text("Privacy",style=MaterialTheme.typography.titleMedium)
        Text("On-device only. No internet access, analytics, mouse monitoring or accessibility service.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Column(Modifier.fillMaxWidth().testTag("studio-detail-end")) {
        Panel("Reset") {
            SectionLink("Reset settings","Restore preferences and appearance; keep designs.",resetSettings, icon = StudioGlyph.Reset)
            MiniDivider()
            SectionLink("Factory reset","Delete Pointify data and restore defaults.",factoryReset, icon = StudioGlyph.ShieldAlert)
        }
    }
}
