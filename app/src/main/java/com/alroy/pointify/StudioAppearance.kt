package com.alroy.pointify

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.Appearance
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.ThemeMode
import kotlin.math.roundToInt

private fun readableOn(color: Color): Color =
    if (color.luminance() > .179f) Color.Black else Color.White

internal fun customizedColors(base: ColorScheme, settings: Appearance, wallpaperColors: Boolean = false): ColorScheme {
    if (wallpaperColors) return base
    var scheme = base
    settings.surface?.let { argb ->
        val surface = Color(argb)
        val text = readableOn(surface)
        fun layer(fraction: Float) = lerp(surface, text, fraction)
        scheme = scheme.copy(
            background = surface, onBackground = text, surface = surface, onSurface = text,
            surfaceVariant = layer(.08f), onSurfaceVariant = text, surfaceTint = Color.Transparent,
            surfaceContainerLowest = surface, surfaceContainerLow = layer(.035f),
            surfaceContainer = layer(.065f), surfaceContainerHigh = layer(.10f),
            surfaceContainerHighest = layer(.13f), outline = layer(.55f), outlineVariant = layer(.30f)
        )
    }
    settings.accent?.let { argb ->
        val accent = Color(argb)
        val container = lerp(scheme.surface, accent, .3f)
        val surface = scheme.surface.luminance()
        val color = accent.luminance()
        val contrast = (maxOf(surface, color) + .05f) / (minOf(surface, color) + .05f)
        val foreground = if (contrast >= 4.5f) accent else readableOn(scheme.surface)
        scheme = scheme.copy(
            primary = foreground, onPrimary = readableOn(foreground),
            secondary = foreground, onSecondary = readableOn(foreground),
            tertiary = foreground, onTertiary = readableOn(foreground),
            primaryContainer = container, onPrimaryContainer = readableOn(container),
            secondaryContainer = container, onSecondaryContainer = readableOn(container),
            tertiaryContainer = container, onTertiaryContainer = readableOn(container)
        )
    }
    settings.foreground?.let {
        val text = Color(it)
        scheme = scheme.copy(onBackground = text, onSurface = text, onSurfaceVariant = text)
    }
    return scheme
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppearanceControls(state: StudioState, change: ((StudioState) -> StudioState) -> Unit) {
    val appearance = state.appearance
    fun update(transform: (Appearance) -> Appearance) {
        change { it.copy(appearance = transform(it.appearance)) }
    }
    Panel("Theme",reset={change { it.copy(theme=ThemeMode.System,dynamic=false,appearance=it.appearance.copy(accent=null,surface=null,foreground=null)) }}) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemeMode.entries.forEach { mode ->
                FilterChip(selected = state.theme == mode, onClick = { change { it.copy(theme = mode) } }, label = { Text(mode.name) })
            }
        }
        ToggleRow("Wallpaper colors", "Override custom app colors with the system palette", state.dynamic) { value -> change { it.copy(dynamic = value) } }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        if(state.dynamic) Text("Your custom colors are saved and return when wallpaper colors are turned off.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        else {
            AppearanceColor("Accent", appearance.accent, MaterialTheme.colorScheme.primary) { value -> update { it.copy(accent = value) } }
            AppearanceColor("Background", appearance.surface, MaterialTheme.colorScheme.surface) { value -> update { it.copy(surface = value) } }
            AppearanceColor("Text", appearance.foreground, MaterialTheme.colorScheme.onSurface) { value -> update { it.copy(foreground = value) } }
        }
    }
    Panel("App interface & layout",reset={update { it.copy(uiScale=1f,textScale=1f,roundedPanels=true,compact=false,bottomNavigation=false) }}) {
        Text("Changes Pointify only, not the mouse pointer.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        AppearanceScale("Interface scale", appearance.uiScale, .85f..1.25f) { value -> update { it.copy(uiScale = value) } }
        AppearanceScale("App text scale", appearance.textScale, .85f..1.3f) { value -> update { it.copy(textScale = value) } }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        ToggleRow("Rounded cards", "Use rounded surfaces", appearance.roundedPanels) { value -> update { it.copy(roundedPanels = value) } }
        ToggleRow("Compact spacing", "Show more content on each screen", appearance.compact) { value -> update { it.copy(compact = value) } }
        ToggleRow("Bottom navigation", "Use the bottom bar on wide screens too", appearance.bottomNavigation) { value -> update { it.copy(bottomNavigation = value) } }
    }
    var confirmAppearanceReset by remember { mutableStateOf(false) }
    TextButton(onClick = { confirmAppearanceReset=true }) {
        Text("Reset app appearance")
    }
    if(confirmAppearanceReset) ConfirmDefaultsDialog("App appearance",{confirmAppearanceReset=false}) {
        change { it.copy(theme=ThemeMode.System,dynamic=false,appearance=Appearance()) }
    }
}

@Composable
private fun AppearanceColor(label: String, value: Int?, default: Color, change: (Int?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(Color(value ?: default.toArgb())))
        Spacer(Modifier.width(12.dp))
        Text(label, Modifier.weight(1f))
        Text(if (value == null) "Default" else "Custom", style = MaterialTheme.typography.labelMedium)
    }
    if (open) ColorDialog(label, value ?: default.toArgb(), { open = false },
        { change(it); open = false }, { change(null); open = false })
}

@Composable
private fun AppearanceScale(label: String, saved: Float, range: ClosedFloatingPointRange<Float>, change: (Float) -> Unit) {
    var pending by remember(saved) { mutableFloatStateOf(saved) }
    Text("$label ${(pending * 100).roundToInt()}%")
    Slider(
        value = pending, onValueChange = { pending = it }, valueRange = range,
        onValueChangeFinished = { change(pending) },
        modifier = Modifier.semantics { contentDescription = label }
    )
}
