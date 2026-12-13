package com.alroy.pointify

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.Appearance
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.ThemeMode
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 31)
class WallpaperAppearancePickerTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun wallpaperKeepsRtlPickersAvailableAndOnlyApplyChangesTheMode() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration =
            Configuration(base.resources.configuration).apply {
                val hebrew = Locale.forLanguageTag("he")
                setLocale(hebrew)
                setLayoutDirection(hebrew)
            }
        val rtl = base.createConfigurationContext(configuration)
        val initial =
            StudioState(
                theme = ThemeMode.Dark,
                dynamic = true,
                appearance =
                Appearance(
                    accent = 0xff123456.toInt(),
                    surface = 0xff202123.toInt(),
                    foreground = 0xffeeeedd.toInt(),
                    compact = true
                )
            )
        val state = mutableStateOf(initial)
        compose.setContent {
            CompositionLocalProvider(
                LocalContext provides rtl,
                LocalConfiguration provides configuration,
                LocalLayoutDirection provides LayoutDirection.Rtl
            ) {
                MaterialTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        AppearanceControls(state.value) { state.value = it(state.value) }
                    }
                }
            }
        }

        val hint = "החלת צבע תחליף את צבעי הטפט בערכת הצבעים המותאמת ששמרת."
        assertColorControls(rtl, hint)

        val accent = compose.onNodeWithText(rtl.getString(R.string.ui_accent))
        // A platform dialog may resolve text in the activity configuration.
        val swatch = compose.onNodeWithContentDescription("3B82F6", substring = true)
        val apply = dialogAction(rtl, base, R.string.ui_apply_color)
        val cancel = dialogAction(rtl, base, R.string.ui_cancel)
        accent.performScrollTo().performClick()
        compose.runOnIdle { assertEquals(initial, state.value) }
        swatch.performScrollTo().performClick()
        cancel.performClick()
        compose.runOnIdle { assertEquals(initial, state.value) }

        accent.performScrollTo().performClick()
        swatch.performScrollTo().performClick()
        apply.performClick()
        compose.runOnIdle {
            assertEquals(
                initial.copy(
                    dynamic = false,
                    appearance = initial.appearance.copy(accent = 0xff3b82f6.toInt())
                ),
                state.value
            )
        }
        compose.onNodeWithText(hint).assertDoesNotExist()
    }

    private fun assertColorControls(rtl: Context, hint: String) {
        compose.onNodeWithText(hint).performScrollTo().assertIsDisplayed()
        listOf(R.string.ui_accent, R.string.ui_background, R.string.ui_text).forEach { label ->
            compose.onNodeWithText(rtl.getString(label)).performScrollTo().assertIsDisplayed()
        }
    }

    private fun dialogAction(rtl: Context, base: Context, label: Int) = compose.onNode(
        (hasText(rtl.getString(label)) or hasText(base.getString(label))) and
            hasAnyAncestor(isDialog())
    )
}
