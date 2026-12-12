package com.alroy.pointify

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
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.core.Appearance
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.ThemeMode

internal data class SuggestedTheme(
    val name: String,
    val mode: ThemeMode,
    val accent: Int,
    val surface: Int,
    val alternateAccent: Int = accent,
    val alternateSurface: Int = surface
) {
    fun applyTo(state: StudioState) = state.copy(
        dynamic = false,
        appearance = state.appearance.copy(accent = accent, surface = surface, foreground = null)
    )

    fun matches(state: StudioState) = !state.dynamic && matchesAppearance(state.appearance)

    fun matchesAppearance(appearance: Appearance) = appearance.accent == accent &&
        appearance.surface == surface && appearance.foreground == null

    fun colorsForMode(dark: Boolean, appearance: Appearance = Appearance()): Appearance {
        val alternate = dark != (mode == ThemeMode.Dark)
        return appearance.copy(
            accent = if (alternate) alternateAccent else accent,
            surface = if (alternate) alternateSurface else surface
        )
    }
}

internal val suggestedThemes = listOf(
    SuggestedTheme(
        "Glacier",
        ThemeMode.Light,
        0xff245da4.toInt(),
        0xfff2f7ff.toInt(),
        0xffa8cbff.toInt(),
        0xff101f33.toInt()
    ),
    SuggestedTheme(
        "Lavender",
        ThemeMode.Light,
        0xff7048a8.toInt(),
        0xfffbf6ff.toInt(),
        0xffd4baff.toInt(),
        0xff241b32.toInt()
    ),
    SuggestedTheme(
        "Matcha",
        ThemeMode.Light,
        0xff376644.toInt(),
        0xfff2f7ec.toInt(),
        0xffb0d6a0.toInt(),
        0xff1c2b1c.toInt()
    ),
    SuggestedTheme(
        "Midnight",
        ThemeMode.Dark,
        0xffa6baff.toInt(),
        0xff141a29.toInt(),
        0xff435ca8.toInt(),
        0xfff0f3ff.toInt()
    ),
    SuggestedTheme(
        "Obsidian",
        ThemeMode.Dark,
        0xfff0c78c.toInt(),
        0xff161616.toInt(),
        0xff80521c.toInt(),
        0xfff6f2ec.toInt()
    ),
    SuggestedTheme(
        "Deep ocean",
        ThemeMode.Dark,
        0xff78d9d0.toInt(),
        0xff10282e.toInt(),
        0xff176c68.toInt(),
        0xffeaf8f7.toInt()
    )
)

internal fun appearanceForMode(appearance: Appearance, dark: Boolean): Appearance =
    suggestedThemes.firstOrNull { it.matchesAppearance(appearance) }
        ?.colorsForMode(dark, appearance) ?: appearance

@RequiresApi(Build.VERSION_CODES.S)
@Composable
internal fun WallpaperPaletteTile(
    state: StudioState,
    dark: Boolean,
    change: ((StudioState) -> StudioState) -> Unit
) {
    val context = LocalContext.current
    val wallpaper = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    val sample = SuggestedTheme(
        "Wallpaper",
        if (dark) ThemeMode.Dark else ThemeMode.Light,
        wallpaper.primary.toArgb(),
        wallpaper.surface.toArgb()
    )
    SuggestedThemeTile(sample, state.dynamic, dark) {
        change { it.copy(dynamic = true) }
    }
}

@Composable
internal fun SuggestedPaletteTitle(state: StudioState) {
    val applied = suggestedThemes.firstOrNull { it.matches(state) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.ui_suggested_themes),
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall
        )
        val selectedLabel = if (state.dynamic) {
            stringResource(R.string.ui_wallpaper_colors)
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
