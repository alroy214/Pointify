package com.alroy.pointify

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal val LocalAppLanguageHost = staticCompositionLocalOf<MainActivity?> { null }

private val appLanguageLabels = linkedMapOf(
    "" to R.string.ui_app_language_system,
    "en" to R.string.ui_app_language_english,
    "he" to R.string.ui_app_language_hebrew,
    "es" to R.string.ui_app_language_spanish
)

@Composable
internal fun AppLanguageRow() {
    val host = LocalAppLanguageHost.current ?: return
    val configuration = LocalConfiguration.current
    val tags = remember(host) { bundledAppLanguageTags(host) }
    val activeTag = remember(host, configuration) { currentAppLanguageTag(host) }
    val options = appLanguageLabels.filterKeys { it.isEmpty() || it in tags }
    var open by remember { mutableStateOf(false) }
    AppLanguagePickerEntry(
        currentLanguage = stringResource(options[activeTag] ?: R.string.ui_app_language_system),
        open = { open = true }
    )
    if (open) {
        AppLanguageDialog(
            options,
            activeTag,
            host.resources.getBoolean(R.bool.pointify_app_translation_review_pending),
            dismiss = { open = false }
        ) { tag ->
            open = false
            changeAppLanguage(host, tag)
        }
    }
}

@Composable
internal fun AppLanguagePickerEntry(currentLanguage: String, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    Surface(
        modifier = Modifier.fillMaxWidth().clip(shape)
            .clickable(role = Role.Button, onClick = open)
            .testTag("app-language-picker"),
        shape = shape,
        color = colors.secondaryContainer
    ) {
        Row(
            modifier = Modifier.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_app_language),
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = colors.onSecondaryContainer
            )
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.ui_app_language),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSecondaryContainer
                )
                Text(
                    currentLanguage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSecondaryContainer
                )
            }
        }
    }
}

@Composable
private fun AppLanguageDialog(
    options: Map<String, Int>,
    activeTag: String,
    reviewPending: Boolean,
    dismiss: () -> Unit,
    select: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.ui_app_language)) },
        text = {
            Column(Modifier.selectableGroup()) {
                options.forEach { (tag, label) ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(tag == activeTag, role = Role.RadioButton) { select(tag) },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = tag == activeTag, onClick = null)
                        Text(stringResource(label), Modifier.padding(start = 12.dp))
                    }
                }
                if (reviewPending) {
                    Text(stringResource(R.string.ui_app_language_review_pending))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}
