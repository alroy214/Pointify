package com.alroy.pointify

import android.content.res.Configuration
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppLanguageTest {
    @Test
    fun pickerRegistryContainsOnlySupportedAppLanguageTags() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tags = bundledAppLanguageTags(context)
        assertTrue("en" in tags)
        assertEquals(tags, tags.intersect(setOf("en", "he", "es")))
        fun settingsLabel(tag: String): String {
            val configuration = Configuration(context.resources.configuration)
            configuration.setLocale(Locale.forLanguageTag(tag))
            return context.createConfigurationContext(configuration).getString(R.string.ui_settings)
        }
        for (tag in tags - "en") {
            assertNotEquals(settingsLabel("en"), settingsLabel(tag))
        }
    }

    @Test
    fun bundledLocalesResolveExpectedLayoutDirectionAndFormattedSizes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tags = bundledAppLanguageTags(context)
        for (tag in tags) {
            val configuration = Configuration(context.resources.configuration)
            configuration.setLocale(Locale.forLanguageTag(tag))
            val localized = context.createConfigurationContext(configuration)
            val expected = if (tag == "he") {
                View.LAYOUT_DIRECTION_RTL
            } else {
                View.LAYOUT_DIRECTION_LTR
            }
            assertEquals(tag, expected, localized.resources.configuration.layoutDirection)
            val size = localized.getString(R.string.ui_pointer_size_summary, "Pointify", 42)
            assertTrue(tag, size.contains("Pointify"))
            assertTrue(tag, size.contains("42"))
            if (tag == "he") {
                assertEquals("עיצוב", localized.getString(Screen.Editor.navLabelRes))
                assertEquals("התאמה אישית", localized.getString(Screen.Editor.titleRes))
            }
        }
    }
}
