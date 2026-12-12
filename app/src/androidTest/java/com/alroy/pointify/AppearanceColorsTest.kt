package com.alroy.pointify

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.alroy.pointify.core.Appearance
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppearanceColorsTest {
    @Test fun everySuggestedThemePreservesPointerAndLayoutSettings() {
        val original =
            StudioState(
                dynamic = true,
                appearance = Appearance(
                    uiScale = 1.2f,
                    textScale = 1.1f,
                    compact = true,
                    roundedPanels = false,
                    bottomNavigation = true,
                    foreground = 0xff000000.toInt()
                )
            )
        assertEquals(6, suggestedThemes.size)
        for (mode in ThemeMode.entries) {
            val initial = original.copy(theme = mode)
            for (theme in suggestedThemes) {
                val applied = theme.applyTo(initial)
                assertTrue(theme.matches(applied))
                assertFalse(applied.dynamic)
                assertEquals(
                    initial.copy(
                        dynamic = false,
                        appearance = initial.appearance.copy(
                            accent = theme.accent,
                            surface = theme.surface,
                            foreground = null
                        )
                    ),
                    applied
                )
                for (base in listOf(lightColorScheme(), darkColorScheme())) {
                    val scheme = customizedColors(base, applied.appearance)
                    val a = scheme.primary.luminance()
                    val b = scheme.surface.luminance()
                    assertTrue((maxOf(a, b) + .05f) / (minOf(a, b) + .05f) >= 4.5f)
                }
                assertFalse(theme.matches(applied.copy(dynamic = true)))
            }
        }
    }

    @Test fun wallpaperPaletteOverridesAllManualColorsWithoutLosingThem() {
        val wallpaper =
            darkColorScheme(
                primary = Color(0xff88ccff),
                surface = Color(0xff202020),
                onSurface = Color.White
            )
        val custom =
            Appearance(
                accent = 0xffeeaa55.toInt(),
                surface = 0xff000000.toInt(),
                foreground = 0xffeeeeee.toInt()
            )
        val enabled = customizedColors(wallpaper, custom, wallpaperColors = true)
        assertEquals(wallpaper.primary, enabled.primary)
        assertEquals(wallpaper.surface, enabled.surface)
        assertEquals(wallpaper.onSurface, enabled.onSurface)
        val disabled = customizedColors(wallpaper, custom, wallpaperColors = false)
        assertEquals(Color(0xffeeaa55), disabled.primary)
        assertEquals(Color.Black, disabled.surface)
        assertEquals(Color(0xffeeeeee), disabled.onSurface)
    }
}
