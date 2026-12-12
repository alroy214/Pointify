package com.alroy.pointify

import com.alroy.pointify.core.Appearance
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletteModeTest {
    @Test
    fun selectingPalettePreservesEveryThemeMode() {
        for (mode in ThemeMode.entries) {
            for (palette in suggestedThemes) {
                val selected = palette.applyTo(StudioState(theme = mode, dynamic = true))
                assertEquals(mode, selected.theme)
                assertFalse(selected.dynamic)
                assertTrue(palette.matches(selected))
                assertTrue(palette.matches(selected.copy(theme = ThemeMode.Dark)))
                assertTrue(palette.matches(selected.copy(theme = ThemeMode.Light)))
            }
        }
    }

    @Test
    fun everyBuiltInPaletteHasIndependentLightAndDarkColors() {
        for (palette in suggestedThemes) {
            val saved = palette.applyTo(StudioState()).appearance
            val light = appearanceForMode(saved, dark = false)
            val dark = appearanceForMode(saved, dark = true)
            assertNotEquals(light.surface, dark.surface)
            assertNotEquals(light.accent, dark.accent)
            assertEquals(saved, appearanceForMode(saved, dark = palette.mode == ThemeMode.Dark))
        }
    }

    @Test
    fun manuallyChosenColorsAreNotReplacedByPaletteVariants() {
        val custom = Appearance(accent = 0xff005500.toInt(), surface = 0xffeeeeee.toInt())
        assertEquals(custom, appearanceForMode(custom, dark = false))
        assertEquals(custom, appearanceForMode(custom, dark = true))
        val palette = suggestedThemes.first().applyTo(StudioState()).appearance
        val edited = palette.copy(foreground = 0xff000000.toInt())
        assertEquals(edited, appearanceForMode(edited, dark = true))
    }
}
