package com.alroy.pointify

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.alroy.foundation.appearance.AppearanceColors
import com.alroy.foundation.appearance.AppearancePanel
import com.alroy.foundation.appearance.AppearanceSettings
import com.alroy.foundation.appearance.AppearanceStrings
import com.alroy.foundation.appearance.AppearanceText
import com.alroy.foundation.appearance.PersonalPalette as SharedPalette
import com.alroy.foundation.appearance.customizedColors as sharedCustomizedColors
import com.alroy.foundation.preferences.PreferencePolicy.ThemeMode as SharedTheme
import com.alroy.pointify.core.Appearance
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.ThemeMode
import kotlin.math.roundToInt

internal fun Appearance.toSharedColors() = AppearanceColors(accent, surface, foreground)

internal fun Appearance.withSharedColors(colors: AppearanceColors) =
    copy(accent = colors.accent, surface = colors.surface, foreground = colors.foreground)

internal fun ThemeMode.toSharedTheme() = when (this) {
    ThemeMode.System -> SharedTheme.SYSTEM
    ThemeMode.Light -> SharedTheme.LIGHT
    ThemeMode.Dark -> SharedTheme.DARK
}

internal fun SharedTheme.toPointifyTheme() = when (this) {
    SharedTheme.SYSTEM -> ThemeMode.System
    SharedTheme.LIGHT -> ThemeMode.Light
    SharedTheme.DARK -> ThemeMode.Dark
}

internal fun StudioState.toSharedSettings() = AppearanceSettings(
    theme = theme.toSharedTheme(),
    dynamic = dynamic,
    appearance = appearance.toSharedColors()
)

internal fun customizedColors(
    base: ColorScheme,
    settings: Appearance,
    wallpaperColors: Boolean = false
): ColorScheme = sharedCustomizedColors(base, settings.toSharedColors(), wallpaperColors)

@Composable
internal fun pointifyAppearanceStrings(): AppearanceStrings {
    val resources = LocalContext.current.resources
    val configuration = LocalConfiguration.current
    return remember(resources, configuration) {
        AppearanceStrings { key, args ->
            val id = when (key) {
                AppearanceText.THEME_APPLY_REPLACE_WALLPAPER -> R.string.theme_apply_replace_wallpaper
                AppearanceText.THEME_APPLY_PALETTE -> R.string.theme_apply_palette
                AppearanceText.UI_APPLY_THEME -> R.string.ui_apply_theme
                AppearanceText.UI_CANCEL -> R.string.ui_cancel
                AppearanceText.UI_THEME -> R.string.ui_theme
                AppearanceText.UI_WALLPAPER_COLORS_REQUIRE_ANDROID_12_OR_LATER -> R.string.ui_wallpaper_colors_require_android_12_or_later
                AppearanceText.UI_CUSTOM_COLORS -> R.string.ui_custom_colors
                AppearanceText.THEME_SAVED_CUSTOM_COLORS -> R.string.theme_saved_custom_colors
                AppearanceText.UI_ACCENT -> R.string.ui_accent
                AppearanceText.UI_BACKGROUND -> R.string.ui_background
                AppearanceText.UI_TEXT -> R.string.ui_text
                AppearanceText.APPEARANCE_DEFAULT -> R.string.appearance_default
                AppearanceText.APPEARANCE_CUSTOM -> R.string.appearance_custom
                AppearanceText.UI_WALLPAPER_COLORS -> R.string.ui_wallpaper_colors
                AppearanceText.PALETTE_GLACIER -> R.string.palette_glacier
                AppearanceText.PALETTE_LAVENDER -> R.string.palette_lavender
                AppearanceText.PALETTE_MATCHA -> R.string.palette_matcha
                AppearanceText.PALETTE_MIDNIGHT -> R.string.palette_midnight
                AppearanceText.PALETTE_OBSIDIAN -> R.string.palette_obsidian
                AppearanceText.PALETTE_DEEP_OCEAN -> R.string.palette_deep_ocean
                AppearanceText.UI_SUGGESTED_THEMES -> R.string.ui_suggested_themes
                AppearanceText.DIALOG_COLOR_TITLE -> R.string.dialog_color_title
                AppearanceText.UI_USE_DEFAULT -> R.string.ui_use_default
                AppearanceText.UI_APPLY_COLOR -> R.string.ui_apply_color
                AppearanceText.A11Y_HUE_SATURATION -> R.string.a11y_hue_saturation
                AppearanceText.A11Y_BRIGHTNESS -> R.string.a11y_brightness
                AppearanceText.A11Y_SELECTED_COLOR -> R.string.a11y_selected_color
                AppearanceText.A11Y_ORIGINAL_COLOR -> R.string.a11y_original_color
                AppearanceText.UI_HEX -> R.string.ui_hex
                AppearanceText.UI_PRESET_COLORS -> R.string.ui_preset_colors
                AppearanceText.A11Y_COLOR_HEX -> R.string.a11y_color_hex
                AppearanceText.UI_MY_COLORS -> R.string.ui_my_colors
                AppearanceText.A11Y_SAVED_COLOR_HEX -> R.string.a11y_saved_color_hex
                AppearanceText.A11Y_REMOVE_SAVED_COLOR -> R.string.a11y_remove_saved_color
                AppearanceText.A11Y_SAVE_COLOR -> R.string.a11y_save_color
                AppearanceText.UI_HOLD_A_SAVED_COLOR_TO_REMOVE_IT -> R.string.ui_hold_a_saved_color_to_remove_it
                AppearanceText.UI_RESTORE_DEFAULTS -> R.string.ui_restore_defaults
                AppearanceText.UI_RESTORE_DEFAULTS_F21743C4 -> R.string.ui_restore_defaults_f21743c4
                AppearanceText.DIALOG_RESET_SECTION_BODY -> R.string.dialog_reset_section_body
                AppearanceText.A11Y_RESET_SECTION -> R.string.a11y_reset_section
                AppearanceText.THEME_SYSTEM -> R.string.theme_system
                AppearanceText.THEME_LIGHT -> R.string.theme_light
                AppearanceText.THEME_DARK -> R.string.theme_dark
            }
            if (args.isEmpty()) resources.getString(id) else resources.getString(id, *args)
        }
    }
}

@Composable
internal fun pointifyPersonalPalette(): SharedPalette {
    val palette = LocalPersonalPalette.current
    return SharedPalette(palette.colors, palette.add, palette.remove)
}

@Composable
internal fun AppearanceControls(
    state: StudioState,
    change: ((StudioState) -> StudioState) -> Unit
) {
    AppearancePanel(
        state = state.toSharedSettings(),
        strings = pointifyAppearanceStrings(),
        change = { update ->
            change { current ->
                val shared = update(current.toSharedSettings())
                current.copy(
                    theme = shared.theme.toPointifyTheme(),
                    dynamic = shared.dynamic,
                    appearance = current.appearance.withSharedColors(shared.appearance)
                )
            }
        },
        palette = pointifyPersonalPalette(),
        panelRadius = if (state.appearance.roundedPanels) 28.dp else 0.dp
    )
    AppearanceLayoutPanel(state.appearance) { update ->
        change { it.copy(appearance = update(it.appearance)) }
    }
    var confirmAppearanceReset by remember { mutableStateOf(false) }
    TextButton(onClick = { confirmAppearanceReset = true }) {
        Text(stringResource(R.string.ui_reset_app_appearance))
    }
    if (confirmAppearanceReset) {
        ConfirmDefaultsDialog(stringResource(R.string.ui_app_appearance), {
            confirmAppearanceReset = false
        }) {
            change { it.copy(theme = ThemeMode.System, dynamic = false, appearance = Appearance()) }
        }
    }
}

@Composable
private fun AppearanceLayoutPanel(
    appearance: Appearance,
    update: ((Appearance) -> Appearance) -> Unit
) {
    Panel(stringResource(R.string.ui_app_interface_layout), reset = {
        update {
            it.copy(
                uiScale = 1f,
                textScale = 1f,
                roundedPanels = true,
                compact = false,
                bottomNavigation = false
            )
        }
    }) {
        Text(
            stringResource(R.string.ui_changes_pointify_only_not_the_mouse_pointer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        AppearanceScale(
            stringResource(R.string.ui_interface_scale),
            appearance.uiScale,
            PointerLimits.UI_SCALE
        ) { value ->
            update { it.copy(uiScale = value) }
        }
        AppearanceScale(
            stringResource(R.string.ui_app_text_scale),
            appearance.textScale,
            PointerLimits.TEXT_SCALE
        ) { value ->
            update { it.copy(textScale = value) }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        ToggleRow(
            stringResource(R.string.ui_rounded_cards),
            stringResource(R.string.ui_use_rounded_surfaces),
            appearance.roundedPanels
        ) { value ->
            update { it.copy(roundedPanels = value) }
        }
        ToggleRow(
            stringResource(R.string.ui_compact_spacing),
            stringResource(R.string.ui_show_more_content_on_each_screen),
            appearance.compact
        ) { value ->
            update { it.copy(compact = value) }
        }
        ToggleRow(
            stringResource(R.string.ui_bottom_navigation),
            stringResource(R.string.ui_use_the_bottom_bar_on_wide_screens_too),
            appearance.bottomNavigation
        ) { value ->
            update { it.copy(bottomNavigation = value) }
        }
    }
}

@Composable
private fun AppearanceScale(
    label: String,
    saved: Float,
    range: ClosedFloatingPointRange<Float>,
    change: (Float) -> Unit
) {
    var pending by remember(saved) { mutableFloatStateOf(saved) }
    Text(
        stringResource(
            R.string.ui_percent_label,
            label,
            (pending * PointerLimits.PERCENT).roundToInt()
        )
    )
    Slider(
        value = pending,
        onValueChange = { pending = it },
        valueRange = range,
        onValueChangeFinished = { change(pending) },
        modifier = Modifier.semantics { contentDescription = label }
    )
}

