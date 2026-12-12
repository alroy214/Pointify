package com.alroy.pointify

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.Appearance
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.ThemeMode
import kotlin.math.roundToInt

private const val READABLE_LUMINANCE = .179f
private const val SURFACE_VARIANT_BLEND = .08f
private const val SURFACE_LOW_BLEND = .035f
private const val SURFACE_BLEND = .065f
private const val SURFACE_HIGH_BLEND = .10f
private const val SURFACE_HIGHEST_BLEND = .13f
private const val OUTLINE_BLEND = .55f
private const val OUTLINE_VARIANT_BLEND = .30f
private const val ACCENT_CONTAINER_BLEND = .3f
private const val CONTRAST_OFFSET = .05f
private const val MIN_TEXT_CONTRAST = 4.5f
private const val SAMPLE_PRIMARY_ALPHA = .72f
private const val SAMPLE_SECONDARY_ALPHA = .48f

private fun readableOn(color: Color): Color =
    if (color.luminance() > READABLE_LUMINANCE) Color.Black else Color.White

internal fun customizedColors(
    base: ColorScheme,
    settings: Appearance,
    wallpaperColors: Boolean = false
): ColorScheme {
    if (wallpaperColors) return base
    val palette = appearanceForMode(settings, base.surface.luminance() <= READABLE_LUMINANCE)
    var scheme = base
    palette.surface?.let { argb ->
        val surface = Color(argb)
        val text = readableOn(surface)
        fun layer(fraction: Float) = lerp(surface, text, fraction)
        scheme = scheme.copy(
            background = surface, onBackground = text, surface = surface, onSurface = text,
            surfaceVariant = layer(
                SURFACE_VARIANT_BLEND
            ),
            onSurfaceVariant = text, surfaceTint = Color.Transparent,
            surfaceContainerLowest = surface, surfaceContainerLow = layer(SURFACE_LOW_BLEND),
            surfaceContainer = layer(
                SURFACE_BLEND
            ),
            surfaceContainerHigh = layer(SURFACE_HIGH_BLEND),
            surfaceContainerHighest = layer(
                SURFACE_HIGHEST_BLEND
            ),
            outline = layer(OUTLINE_BLEND), outlineVariant = layer(OUTLINE_VARIANT_BLEND)
        )
    }
    palette.accent?.let { argb ->
        val accent = Color(argb)
        val container = lerp(scheme.surface, accent, ACCENT_CONTAINER_BLEND)
        val surface = scheme.surface.luminance()
        val color = accent.luminance()
        val contrast =
            (maxOf(surface, color) + CONTRAST_OFFSET) / (minOf(surface, color) + CONTRAST_OFFSET)
        val foreground = if (contrast >= MIN_TEXT_CONTRAST) accent else readableOn(scheme.surface)
        scheme = scheme.copy(
            primary = foreground, onPrimary = readableOn(foreground),
            secondary = foreground, onSecondary = readableOn(foreground),
            tertiary = foreground, onTertiary = readableOn(foreground),
            primaryContainer = container, onPrimaryContainer = readableOn(container),
            secondaryContainer = container, onSecondaryContainer = readableOn(container),
            tertiaryContainer = container, onTertiaryContainer = readableOn(container)
        )
    }
    palette.foreground?.let {
        val text = Color(it)
        scheme = scheme.copy(onBackground = text, onSurface = text, onSurfaceVariant = text)
    }
    return scheme
}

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
        "Glacier", ThemeMode.Light, 0xff245da4.toInt(), 0xfff2f7ff.toInt(),
        0xffa8cbff.toInt(), 0xff101f33.toInt()
    ),
    SuggestedTheme(
        "Lavender", ThemeMode.Light, 0xff7048a8.toInt(), 0xfffbf6ff.toInt(),
        0xffd4baff.toInt(), 0xff241b32.toInt()
    ),
    SuggestedTheme(
        "Matcha", ThemeMode.Light, 0xff376644.toInt(), 0xfff2f7ec.toInt(),
        0xffb0d6a0.toInt(), 0xff1c2b1c.toInt()
    ),
    SuggestedTheme(
        "Midnight", ThemeMode.Dark, 0xffa6baff.toInt(), 0xff141a29.toInt(),
        0xff435ca8.toInt(), 0xfff0f3ff.toInt()
    ),
    SuggestedTheme(
        "Obsidian", ThemeMode.Dark, 0xfff0c78c.toInt(), 0xff161616.toInt(),
        0xff80521c.toInt(), 0xfff6f2ec.toInt()
    ),
    SuggestedTheme(
        "Deep ocean", ThemeMode.Dark, 0xff78d9d0.toInt(), 0xff10282e.toInt(),
        0xff176c68.toInt(), 0xffeaf8f7.toInt()
    )
)

internal fun appearanceForMode(appearance: Appearance, dark: Boolean): Appearance =
    suggestedThemes.firstOrNull { it.matchesAppearance(appearance) }
        ?.colorsForMode(dark, appearance) ?: appearance

@Composable
private fun ThemeSample(theme: SuggestedTheme, dark: Boolean, modifier: Modifier = Modifier) {
    val colors = customizedColors(
        if (dark) darkColorScheme() else lightColorScheme(),
        Appearance(accent = theme.accent, surface = theme.surface)
    )
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).background(colors.surface).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(colors.primary))
            Box(
                Modifier.width(
                    42.dp
                ).height(
                    5.dp
                ).clip(CircleShape).background(colors.onSurface.copy(alpha = SAMPLE_PRIMARY_ALPHA))
            )
        }
        Column(
            Modifier.fillMaxWidth().clip(
                RoundedCornerShape(9.dp)
            ).background(colors.surfaceContainerHigh).padding(9.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                Modifier.fillMaxWidth(
                    SAMPLE_PRIMARY_ALPHA
                ).height(5.dp).clip(CircleShape).background(colors.onSurface.copy(alpha = .65f))
            )
            Box(
                Modifier.fillMaxWidth(
                    SAMPLE_SECONDARY_ALPHA
                ).height(4.dp).clip(CircleShape).background(colors.onSurface.copy(alpha = .36f))
            )
            Box(Modifier.width(44.dp).height(13.dp).clip(CircleShape).background(colors.primary))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                colors.primary,
                colors.primaryContainer,
                colors.surfaceContainerHighest,
                colors.onSurface
            ).forEach { color ->
                Box(Modifier.weight(1f).height(12.dp).clip(CircleShape).background(color))
            }
        }
    }
}

@Composable
private fun SuggestedThemeStrip(
    state: StudioState,
    change: ((StudioState) -> StudioState) -> Unit,
    dark: Boolean,
    wallpaperSupported: Boolean
) {
    val context = LocalContext.current
    var preview by remember { mutableStateOf<SuggestedTheme?>(null) }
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
    Row(
        Modifier.fillMaxWidth().testTag(
            "suggested-themes-strip"
        ).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && wallpaperSupported) {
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
        suggestedThemes.forEach { theme ->
            SuggestedThemeTile(theme, theme.matches(state), dark) { preview = theme }
        }
    }
    preview?.let { theme ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(theme.displayLabel()) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ThemeSample(theme, dark, Modifier.fillMaxWidth())
                    val message = if (state.dynamic) {
                        R.string.theme_apply_replace_wallpaper
                    } else {
                        R.string.theme_apply_palette
                    }
                    Text(stringResource(message))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    change { theme.applyTo(it) }
                    preview = null
                }) { Text(stringResource(R.string.ui_apply_theme)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    preview = null
                }) { Text(stringResource(R.string.ui_cancel)) }
            }
        )
    }
}

@Composable
private fun SuggestedThemeTile(
    theme: SuggestedTheme,
    selected: Boolean,
    dark: Boolean,
    open: () -> Unit
) {
    val colors = theme.colorsForMode(dark)
    val accent = Color(requireNotNull(colors.accent))
    val surface = Color(requireNotNull(colors.surface))
    val foreground = readableOn(surface)
    Column(
        Modifier.width(76.dp).clip(RoundedCornerShape(12.dp))
            .testTag("theme-" + theme.name).clickable(role = Role.Button, onClick = {
                open()
            })
            .semantics { this.selected = selected },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = surface,
            border = BorderStroke(
                if (selected) 2.dp else 1.dp,
                if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                }
            ),
            modifier = Modifier.fillMaxWidth().height(42.dp)
        ) {
            Row(
                Modifier.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Box(Modifier.size(17.dp).clip(CircleShape).background(accent))
                Spacer(Modifier.width(4.dp))
                Box(
                    Modifier.size(
                        12.dp
                    ).clip(
                        CircleShape
                    ).background(lerp(surface, accent, ACCENT_CONTAINER_BLEND))
                )
                Spacer(Modifier.width(4.dp))
                Box(Modifier.size(8.dp).clip(CircleShape).background(foreground))
            }
        }
        Text(
            theme.displayLabel(),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppearanceControls(
    state: StudioState,
    change: ((StudioState) -> StudioState) -> Unit
) {
    val dark = when (state.theme) {
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
        ThemeMode.System -> isSystemInDarkTheme()
    }
    val appearance = appearanceForMode(state.appearance, dark)
    val wallpaperSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val wallpaperActive = wallpaperSupported && state.dynamic
    fun update(transform: (Appearance) -> Appearance) {
        change { it.copy(appearance = transform(it.appearance)) }
    }
    fun updateColors(transform: (Appearance) -> Appearance) {
        change { it.copy(appearance = transform(appearanceForMode(it.appearance, dark))) }
    }
    Panel(stringResource(R.string.ui_theme), reset = {
        change {
            it.copy(
                theme = ThemeMode.System,
                dynamic = false,
                appearance = it.appearance.copy(accent = null, surface = null, foreground = null)
            )
        }
    }) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemeMode.entries.forEach { mode ->
                FilterChip(selected = state.theme == mode, onClick = {
                    change { it.copy(theme = mode) }
                }, label = { Text(mode.displayLabel()) })
            }
        }
        if (!wallpaperSupported) {
            Text(
                stringResource(R.string.ui_wallpaper_colors_require_android_12_or_later),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SuggestedThemeStrip(
            if (wallpaperSupported) state else state.copy(dynamic = false),
            change,
            dark,
            wallpaperSupported
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        AppearanceCustomColors(appearance, wallpaperActive, ::updateColors)
    }
    AppearanceLayoutPanel(appearance, ::update)
    var confirmAppearanceReset by remember { mutableStateOf(false) }
    TextButton(onClick = { confirmAppearanceReset = true }) {
        Text(stringResource(R.string.ui_reset_app_appearance))
    }
    if (confirmAppearanceReset) {
        ConfirmDefaultsDialog(stringResource(R.string.ui_app_appearance), {
            confirmAppearanceReset =
                false
        }) {
            change { it.copy(theme = ThemeMode.System, dynamic = false, appearance = Appearance()) }
        }
    }
}

@Composable
private fun AppearanceCustomColors(
    appearance: Appearance,
    wallpaperActive: Boolean,
    update: ((Appearance) -> Appearance) -> Unit
) {
    Text(stringResource(R.string.ui_custom_colors), style = MaterialTheme.typography.titleSmall)
    if (wallpaperActive) {
        Text(
            stringResource(
                R.string.theme_saved_custom_colors
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else {
        AppearanceColor(
            stringResource(R.string.ui_accent),
            appearance.accent,
            MaterialTheme.colorScheme.primary
        ) { value ->
            update { it.copy(accent = value) }
        }
        AppearanceColor(
            stringResource(R.string.ui_background),
            appearance.surface,
            MaterialTheme.colorScheme.surface
        ) { value ->
            update { it.copy(surface = value) }
        }
        AppearanceColor(
            stringResource(R.string.ui_text),
            appearance.foreground,
            MaterialTheme.colorScheme.onSurface
        ) { value ->
            update { it.copy(foreground = value) }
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
private fun AppearanceColor(label: String, value: Int?, default: Color, change: (Int?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(Color(value ?: default.toArgb())))
        Spacer(Modifier.width(12.dp))
        Text(label, Modifier.weight(1f))
        Text(
            if (value ==
                null
            ) {
                stringResource(R.string.appearance_default)
            } else {
                stringResource(R.string.appearance_custom)
            },
            style = MaterialTheme.typography.labelMedium
        )
    }
    if (open) {
        ColorDialog(
            label,
            value ?: default.toArgb(),
            { open = false },
            {
                change(it)
                open = false
            },
            {
                change(null)
                open = false
            }
        )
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

@Composable
private fun SuggestedTheme.displayLabel(): String = stringResource(
    when (name) {
        "Wallpaper" -> R.string.ui_wallpaper_colors
        "Glacier" -> R.string.palette_glacier
        "Lavender" -> R.string.palette_lavender
        "Matcha" -> R.string.palette_matcha
        "Midnight" -> R.string.palette_midnight
        "Obsidian" -> R.string.palette_obsidian
        "Deep ocean" -> R.string.palette_deep_ocean
        else -> error("Unknown built-in palette")
    }
)
