package com.alroy.foundation.appearance

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import com.alroy.foundation.preferences.PreferencePolicy.ThemeMode

data class SuggestedTheme(
    val name: String,
    val mode: ThemeMode,
    val accent: Int,
    val surface: Int,
    val alternateAccent: Int = accent,
    val alternateSurface: Int = surface
) {
    fun applyTo(state: AppearanceSettings) = state.copy(
        dynamic = false,
        appearance = state.appearance.copy(accent = accent, surface = surface, foreground = null)
    )

    fun matches(state: AppearanceSettings) = !state.dynamic && matchesAppearance(state.appearance)

    fun matchesAppearance(appearance: AppearanceColors) = appearance.accent == accent &&
        appearance.surface == surface && appearance.foreground == null

    fun colorsForMode(
        dark: Boolean,
        appearance: AppearanceColors = AppearanceColors()
    ): AppearanceColors {
        val alternate = dark != (mode == ThemeMode.DARK)
        return appearance.copy(
            accent = if (alternate) alternateAccent else accent,
            surface = if (alternate) alternateSurface else surface
        )
    }
}

val suggestedThemes = listOf(
    SuggestedTheme(
        "Glacier",
        ThemeMode.LIGHT,
        0xff245da4.toInt(),
        0xfff2f7ff.toInt(),
        0xffa8cbff.toInt(),
        0xff101f33.toInt()
    ),
    SuggestedTheme(
        "Lavender",
        ThemeMode.LIGHT,
        0xff7048a8.toInt(),
        0xfffbf6ff.toInt(),
        0xffd4baff.toInt(),
        0xff241b32.toInt()
    ),
    SuggestedTheme(
        "Matcha",
        ThemeMode.LIGHT,
        0xff376644.toInt(),
        0xfff2f7ec.toInt(),
        0xffb0d6a0.toInt(),
        0xff1c2b1c.toInt()
    ),
    SuggestedTheme(
        "Midnight",
        ThemeMode.DARK,
        0xffa6baff.toInt(),
        0xff141a29.toInt(),
        0xff435ca8.toInt(),
        0xfff0f3ff.toInt()
    ),
    SuggestedTheme(
        "Obsidian",
        ThemeMode.DARK,
        0xfff0c78c.toInt(),
        0xff161616.toInt(),
        0xff80521c.toInt(),
        0xfff6f2ec.toInt()
    ),
    SuggestedTheme(
        "Deep ocean",
        ThemeMode.DARK,
        0xff78d9d0.toInt(),
        0xff10282e.toInt(),
        0xff176c68.toInt(),
        0xffeaf8f7.toInt()
    )
)

fun appearanceForMode(appearance: AppearanceColors, dark: Boolean): AppearanceColors =
    suggestedThemes.firstOrNull { it.matchesAppearance(appearance) }
        ?.colorsForMode(dark, appearance) ?: appearance

@RequiresApi(Build.VERSION_CODES.S)
@Composable
internal fun WallpaperPaletteTile(
    state: AppearanceSettings,
    dark: Boolean,
    change: ((AppearanceSettings) -> AppearanceSettings) -> Unit
) {
    val context = LocalContext.current
    val wallpaper = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    val sample = SuggestedTheme(
        "Wallpaper",
        if (dark) ThemeMode.DARK else ThemeMode.LIGHT,
        wallpaper.primary.toArgb(),
        wallpaper.surface.toArgb()
    )
    SuggestedThemeTile(sample, state.dynamic, dark) {
        change { it.copy(dynamic = true) }
    }
}

@Composable
internal fun SuggestedPaletteTitle(state: AppearanceSettings) {
    val applied = suggestedThemes.firstOrNull { it.matches(state) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label(AppearanceText.UI_SUGGESTED_THEMES),
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall
        )
        val selectedLabel = if (state.dynamic) {
            label(AppearanceText.UI_WALLPAPER_COLORS)
        } else {
            applied?.displayLabel()
        }
        selectedLabel?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}
