package com.alroy.pointify

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private val MinCompactWidth = 268.dp
private const val MAX_COMPACT_FONT_SCALE = 1.3f

@Composable
internal fun LibraryImportAndEditActions(
    canImport: Boolean,
    importImage: () -> Unit,
    importDesign: () -> Unit,
    canEditNew: Boolean,
    editNew: () -> Unit,
    editNewTag: String = "library-edit-new"
) {
    val actions = listOf(
        LibraryAction(
            R.string.ui_import_image,
            StudioGlyph.Image.drawable,
            "import-image",
            canImport,
            importImage
        ),
        LibraryAction(
            R.string.ui_import_design,
            StudioGlyph.Import.drawable,
            "import-design",
            canImport,
            importDesign
        ),
        LibraryAction(
            R.string.ui_library_edit_new_cursor,
            R.drawable.ic_pointify_tile,
            editNewTag,
            canEditNew,
            editNew
        )
    )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= MinCompactWidth &&
            LocalDensity.current.fontScale <= MAX_COMPACT_FONT_SCALE
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                actions.forEach { action -> LibraryActionButton(action, Modifier.weight(1f)) }
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                actions.forEach { action -> LibraryActionButton(action, Modifier.fillMaxWidth()) }
            }
        }
    }
}

private data class LibraryAction(
    @StringRes val label: Int,
    @DrawableRes val icon: Int,
    val tag: String,
    val enabled: Boolean,
    val onClick: () -> Unit
)

@Composable
private fun LibraryActionButton(action: LibraryAction, modifier: Modifier) {
    OutlinedButton(
        onClick = action.onClick,
        enabled = action.enabled,
        modifier = modifier.testTag(action.tag),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            StudioVectorIcon(action.icon, StudioDimensions.ActionIcon)
            Text(stringResource(action.label), textAlign = TextAlign.Center)
        }
    }
}
