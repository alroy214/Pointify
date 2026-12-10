package com.alroy.pointify

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.SavedPointer

internal val editorActionShape = RoundedCornerShape(StudioDimensions.SectionCornerRadius)

@Composable
internal fun EditorSecondaryButton(
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = editorActionShape,
        border = BorderStroke(1.dp, scheme.outlineVariant),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = scheme.surfaceContainerLow,
            contentColor = scheme.onSurface
        ),
        content = content
    )
}

internal data class DesignActions(
    val ids: Set<String>,
    val enabled: Boolean,
    val export: (SavedPointer) -> Unit,
    val share: (SavedPointer) -> Unit,
    val remove: (SavedPointer) -> Unit
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DesignSaveActions(
    hasSavedDesign: Boolean,
    enabled: Boolean,
    save: () -> Unit,
    saveNew: () -> Unit,
    canApply: Boolean,
    apply: () -> Unit,
    more: @Composable () -> Unit
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(StudioDimensions.IconGap),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        val colors = MaterialTheme.colorScheme
        OutlinedButton(
            onClick = apply,
            enabled = canApply,
            modifier = Modifier.testTag("apply-design"),
            shape = editorActionShape,
            border = BorderStroke(1.dp, if (canApply) colors.primary else colors.outlineVariant)
        ) {
            Text(stringResource(R.string.ui_apply))
        }
        Button(
            onClick = if (hasSavedDesign) save else saveNew,
            enabled = enabled,
            modifier = Modifier.testTag(if (hasSavedDesign) "save-design" else "save-new-design"),
            shape = editorActionShape
        ) {
            Text(stringResource(R.string.ui_save))
        }
        more()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EditorFileActions(
    enabled: Boolean,
    canPreview: Boolean,
    preview: () -> Unit,
    previewSeconds: Int,
    cancelPreview: () -> Unit,
    importImage: () -> Unit,
    importDesign: () -> Unit,
    aiDesigner: @Composable () -> Unit = {},
    exportMenu: @Composable () -> Unit = {}
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        EditorPreviewActions(canPreview, preview, previewSeconds, cancelPreview)
        aiDesigner()
        EditorImportMenu(enabled, importImage, importDesign)
        exportMenu()
    }
}

@Composable
private fun EditorPreviewActions(
    canPreview: Boolean,
    preview: () -> Unit,
    previewSeconds: Int,
    cancelPreview: () -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        EditorSecondaryButton(
            onClick = preview,
            enabled = canPreview,
            modifier = Modifier.testTag("preview-design")
        ) {
            ActionGlyph(StudioGlyph.Preview)
            Spacer(Modifier.width(StudioDimensions.CompactIconGap))
            Text(
                if (previewSeconds >
                    0
                ) {
                    stringResource(R.string.ui_preview_1_ds, previewSeconds)
                } else {
                    stringResource(R.string.ui_preview)
                }
            )
        }
        if (previewSeconds >
            0
        ) {
            TextButton(
                onClick = cancelPreview,
                modifier = Modifier.testTag("cancel-preview")
            ) {
                Text(stringResource(R.string.ui_cancel))
            }
        }
    }
}

@Composable
private fun EditorImportMenu(enabled: Boolean, importImage: () -> Unit, importDesign: () -> Unit) {
    var importMenu by remember { mutableStateOf(false) }
    Box {
        EditorSecondaryButton(onClick = {
            importMenu = true
        }, enabled = enabled, modifier = Modifier.testTag("editor-import")) {
            ActionGlyph(StudioGlyph.Import)
            Spacer(Modifier.width(StudioDimensions.CompactIconGap))
            Text(stringResource(R.string.ui_import))
        }
        DropdownMenu(expanded = importMenu, onDismissRequest = { importMenu = false }) {
            DropdownMenuItem(text = {
                Text(stringResource(R.string.ui_import_image))
            }, leadingIcon = { ActionGlyph(StudioGlyph.Image) }, onClick = {
                importMenu =
                    false
                importImage()
            })
            DropdownMenuItem(text = {
                Text(stringResource(R.string.ui_import_design))
            }, leadingIcon = { ActionGlyph(StudioGlyph.Import) }, onClick = {
                importMenu =
                    false
                importDesign()
            })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DesignImportActions(
    enabled: Boolean,
    importImage: () -> Unit,
    importDesign: () -> Unit
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(StudioDimensions.IconGap),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        OutlinedButton(
            onClick = importImage,
            enabled = enabled,
            modifier = Modifier.testTag("import-image")
        ) {
            ActionGlyph(StudioGlyph.Image)
            Spacer(Modifier.width(StudioDimensions.IconGap))
            Text(stringResource(R.string.ui_import_image))
        }
        OutlinedButton(
            onClick = importDesign,
            enabled = enabled,
            modifier = Modifier.testTag("import-design")
        ) {
            ActionGlyph(StudioGlyph.Import)
            Spacer(Modifier.width(StudioDimensions.IconGap))
            Text(stringResource(R.string.ui_import_design))
        }
    }
}
