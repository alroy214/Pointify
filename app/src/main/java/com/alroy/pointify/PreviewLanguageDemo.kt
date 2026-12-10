package com.alroy.pointify

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.util.Locale

private enum class DemoLanguage(
    val tag: String,
    val label: String,
    val direction: LayoutDirection
) {
    ENGLISH("en", "English", LayoutDirection.Ltr),
    HEBREW("he", "עברית", LayoutDirection.Rtl),
    SPANISH("es", "Español", LayoutDirection.Ltr)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PreviewLanguageDemo() {
    val context = LocalContext.current
    if (!context.packageName.endsWith(".preview")) return
    var language by rememberSaveable { mutableStateOf(DemoLanguage.ENGLISH) }
    Panel(stringResource(R.string.locale_demo_title)) {
        Text(stringResource(R.string.locale_demo_explanation))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DemoLanguage.entries.forEach { choice ->
                FilterChip(
                    selected = language == choice,
                    onClick = { language = choice },
                    label = { Text(choice.label) },
                    modifier = Modifier.testTag("language-demo-" + choice.tag)
                )
            }
        }
        val localized = remember(context, language) { localizedContext(context, language.tag) }
        CompositionLocalProvider(LocalLayoutDirection provides language.direction) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(localized.getString(R.string.ui_settings))
                Text(localized.getString(R.string.ui_save))
                Text(localized.getString(R.string.ui_apply_pointer))
                Text(localized.resources.getQuantityString(R.plurals.ui_design_count, 2, 2))
            }
        }
    }
}

private fun localizedContext(context: Context, tag: String): Context {
    val config = Configuration(context.resources.configuration)
    config.setLocale(Locale.forLanguageTag(tag))
    return context.createConfigurationContext(config)
}
