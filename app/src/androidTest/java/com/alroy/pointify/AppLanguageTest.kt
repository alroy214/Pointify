package com.alroy.pointify

import android.content.res.Configuration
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
    @Test fun pickerRegistryContainsOnlySupportedAppLanguageTags() {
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
}
