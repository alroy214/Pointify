package com.alroy.pointify

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ActionGlyphTest {
    @Test
    fun allStaticActionGlyphsRenderVisiblePixels() {
        val resources = StudioGlyph.entries.map { it.drawable } + listOf(
            R.drawable.ic_action_back,
            R.drawable.ic_action_expand,
            R.drawable.ic_action_nav_editor,
            R.drawable.ic_action_nav_home,
            R.drawable.ic_action_nav_library,
            R.drawable.ic_action_nav_settings,
            R.drawable.ic_action_overflow,
            R.drawable.ic_action_reset_filled,
            R.drawable.ic_action_save,
            R.drawable.ic_action_save_new,
            R.drawable.ic_chevron_end
        )
        assertEquals(28, resources.distinct().size)
        resources.forEach { id ->
            val pixels = render(id, View.LAYOUT_DIRECTION_LTR)
            assertTrue("Empty icon resource $id", pixels.any { Color.alpha(it) > 0 })
            assertTrue(
                "Icon has no transparent background $id",
                pixels.any { Color.alpha(it) == 0 }
            )
        }
    }

    @Test
    fun communityGlyphUsesTheExistingNavigationDrawable() {
        assertEquals(R.drawable.ic_action_nav_community, StudioGlyph.Community.drawable)
    }

    @Test
    fun saveAsNewGlyphDoesNotClipAtRightEdge() {
        val pixels = render(R.drawable.ic_action_save_new, View.LAYOUT_DIRECTION_LTR)
        assertTrue(
            (0 until ICON_SIZE).all { row ->
                Color.alpha(pixels[row * ICON_SIZE + ICON_SIZE - 1]) == 0
            }
        )
    }

    @Test
    fun directionalGlyphsMirrorInRtl() {
        listOf(R.drawable.ic_action_back, R.drawable.ic_chevron_end).forEach { id ->
            val ltr = render(id, View.LAYOUT_DIRECTION_LTR)
            val rtl = render(id, View.LAYOUT_DIRECTION_RTL)
            assertTrue("Directional icon did not mirror: $id", !ltr.contentEquals(rtl))
        }
    }

    private fun render(id: Int, direction: Int): IntArray {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val drawable = requireNotNull(context.getDrawable(id)).mutate()
        drawable.layoutDirection = direction
        drawable.setBounds(0, 0, ICON_SIZE, ICON_SIZE)
        val bitmap = Bitmap.createBitmap(ICON_SIZE, ICON_SIZE, Bitmap.Config.ARGB_8888)
        try {
            drawable.draw(Canvas(bitmap))
            return IntArray(ICON_SIZE * ICON_SIZE).also {
                bitmap.getPixels(it, 0, ICON_SIZE, 0, 0, ICON_SIZE, ICON_SIZE)
            }
        } finally {
            bitmap.recycle()
        }
    }

    companion object {
        private const val ICON_SIZE = 96
    }
}
