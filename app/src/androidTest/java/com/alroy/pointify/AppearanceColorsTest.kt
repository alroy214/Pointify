package com.alroy.pointify

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.alroy.pointify.core.Appearance
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppearanceColorsTest {
    @Test fun wallpaperPaletteOverridesAllManualColorsWithoutLosingThem() {
        val wallpaper = darkColorScheme(primary=Color(0xff88ccff), surface=Color(0xff202020), onSurface=Color.White)
        val custom = Appearance(accent=0xffeeaa55.toInt(), surface=0xff000000.toInt(), foreground=0xffeeeeee.toInt())
        val enabled = customizedColors(wallpaper, custom, wallpaperColors=true)
        assertEquals(wallpaper.primary, enabled.primary)
        assertEquals(wallpaper.surface, enabled.surface)
        assertEquals(wallpaper.onSurface, enabled.onSurface)
        val disabled = customizedColors(wallpaper, custom, wallpaperColors=false)
        assertEquals(Color(0xffeeaa55), disabled.primary)
        assertEquals(Color.Black, disabled.surface)
        assertEquals(Color(0xffeeeeee), disabled.onSurface)
    }
}
