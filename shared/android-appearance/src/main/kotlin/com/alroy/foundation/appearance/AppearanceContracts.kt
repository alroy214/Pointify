package com.alroy.foundation.appearance

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.alroy.foundation.preferences.PreferencePolicy.ThemeMode

data class AppearanceColors(
    val accent: Int? = null,
    val surface: Int? = null,
    val foreground: Int? = null
)

data class AppearanceSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamic: Boolean = false,
    val appearance: AppearanceColors = AppearanceColors()
)

data class PersonalPalette(
    val colors: List<Int> = emptyList(),
    val add: (Int) -> Unit = {},
    val remove: (Int) -> Unit = {}
)

enum class AppearanceText {
    THEME_APPLY_REPLACE_WALLPAPER,
    THEME_APPLY_PALETTE,
    UI_APPLY_THEME,
    UI_CANCEL,
    UI_THEME,
    UI_WALLPAPER_COLORS_REQUIRE_ANDROID_12_OR_LATER,
    UI_CUSTOM_COLORS,
    THEME_SAVED_CUSTOM_COLORS,
    UI_ACCENT,
    UI_BACKGROUND,
    UI_TEXT,
    APPEARANCE_DEFAULT,
    APPEARANCE_CUSTOM,
    UI_WALLPAPER_COLORS,
    PALETTE_GLACIER,
    PALETTE_LAVENDER,
    PALETTE_MATCHA,
    PALETTE_MIDNIGHT,
    PALETTE_OBSIDIAN,
    PALETTE_DEEP_OCEAN,
    UI_SUGGESTED_THEMES,
    DIALOG_COLOR_TITLE,
    UI_USE_DEFAULT,
    UI_APPLY_COLOR,
    A11Y_HUE_SATURATION,
    A11Y_BRIGHTNESS,
    A11Y_SELECTED_COLOR,
    A11Y_ORIGINAL_COLOR,
    UI_HEX,
    UI_PRESET_COLORS,
    A11Y_COLOR_HEX,
    UI_MY_COLORS,
    A11Y_SAVED_COLOR_HEX,
    A11Y_REMOVE_SAVED_COLOR,
    A11Y_SAVE_COLOR,
    SAVED_COLOR_REMOVE_HINT,
    UI_RESTORE_DEFAULTS,
    UI_RESTORE_DEFAULTS_F21743C4,
    DIALOG_RESET_SECTION_BODY,
    A11Y_RESET_SECTION,
    THEME_SYSTEM,
    THEME_LIGHT,
    THEME_DARK
}

fun interface AppearanceStrings {
    fun text(key: AppearanceText, vararg args: Any): String
}

private val LocalAppearanceStrings = staticCompositionLocalOf<AppearanceStrings> {
    error("The host must provide localized appearance strings")
}
private val LocalPanelRadius = staticCompositionLocalOf { 28.dp }
internal val LocalPersonalPalette = staticCompositionLocalOf { PersonalPalette() }

@Composable
internal fun label(key: AppearanceText, vararg args: Any): String =
    LocalAppearanceStrings.current.text(key, *args)

@Composable
internal fun ThemeMode.displayLabel(): String = label(
    when (this) {
        ThemeMode.SYSTEM -> AppearanceText.THEME_SYSTEM
        ThemeMode.LIGHT -> AppearanceText.THEME_LIGHT
        ThemeMode.DARK -> AppearanceText.THEME_DARK
    }
)

internal object AppearanceDimensions {
    val ContentGap = 12.dp
    val MinTouchTarget = 48.dp
    val SwatchSize = 48.dp
}

@Composable
fun AppearancePanel(
    state: AppearanceSettings,
    strings: AppearanceStrings,
    change: ((AppearanceSettings) -> AppearanceSettings) -> Unit,
    palette: PersonalPalette = PersonalPalette(),
    panelRadius: Dp = 28.dp
) {
    CompositionLocalProvider(
        LocalAppearanceStrings provides strings,
        LocalPersonalPalette provides palette,
        LocalPanelRadius provides panelRadius
    ) {
        AppearanceControls(state, change)
    }
}

@Composable
fun SharedColorDialog(
    strings: AppearanceStrings,
    palette: PersonalPalette,
    label: String,
    value: Int,
    dismiss: () -> Unit,
    choose: (Int) -> Unit,
    reset: (() -> Unit)? = null
) {
    CompositionLocalProvider(
        LocalAppearanceStrings provides strings,
        LocalPersonalPalette provides palette
    ) {
        SharedColorDialogContent(label, value, dismiss, choose, reset)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Panel(title: String, reset: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    var confirmReset by remember { mutableStateOf(false) }
    Card(
        shape = RoundedCornerShape(LocalPanelRadius.current),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(AppearanceDimensions.ContentGap)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                val description = label(AppearanceText.A11Y_RESET_SECTION, title)
                TooltipBox(
                    positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
                    tooltip = {
                        PlainTooltip { Text(label(AppearanceText.UI_RESTORE_DEFAULTS_F21743C4)) }
                    },
                    state = rememberTooltipState()
                ) {
                    IconButton(
                        onClick = { confirmReset = true },
                        modifier = Modifier.semantics { contentDescription = description }
                    ) { ResetIcon() }
                }
            }
            content()
        }
    }
    if (confirmReset) ConfirmDefaultsDialog(title, { confirmReset = false }, reset)
}

@Composable
internal fun ConfirmDefaultsDialog(section: String, dismiss: () -> Unit, reset: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(label(AppearanceText.UI_RESTORE_DEFAULTS)) },
        text = { Text(label(AppearanceText.DIALOG_RESET_SECTION_BODY, section)) },
        confirmButton = {
            TextButton(onClick = {
                dismiss()
                reset()
            }) { Text(label(AppearanceText.UI_RESTORE_DEFAULTS_F21743C4)) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(label(AppearanceText.UI_CANCEL)) } }
    )
}

@Composable
private fun ResetIcon() {
    val color = LocalContentColor.current
    val path = remember {
        PathParser().parsePathString(
            "M17.65,6.35 C16.2,4.9 14.21,4 12,4 C7.58,4 4,7.58 4,12 " +
                "C4,16.42 7.58,20 12,20 C15.73,20 18.84,17.45 19.73,14 L17.65,14 " +
                "C16.83,16.33 14.61,18 12,18 C8.69,18 6,15.31 6,12 " +
                "C6,8.69 8.69,6 12,6 C13.66,6 15.14,6.69 16.22,7.78 L13,11 H20 V4 Z"
        ).toPath()
    }
    Canvas(Modifier.size(20.dp)) {
        scale(size.width / 24f, size.height / 24f, Offset.Zero) { drawPath(path, color) }
    }
}
