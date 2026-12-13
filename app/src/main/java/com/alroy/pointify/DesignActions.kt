package com.alroy.pointify

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
    val remove: (SavedPointer) -> Unit,
    val publish: ((SavedPointer) -> Unit)? = null
) {
    fun publishAction(profile: SavedPointer): (() -> Unit)? =
        publish?.takeIf { profile.canPublishFromStudio }?.let { action -> { action(profile) } }
}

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
    importImage: () -> Unit,
    importDesign: () -> Unit,
    aiDesigner: @Composable () -> Unit,
    shareMenu: @Composable () -> Unit,
    exportMenu: @Composable () -> Unit,
    publish: (() -> Unit)? = null
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(StudioDimensions.IconGap),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        aiDesigner()
        shareMenu()
        if (publish != null) {
            EditorToolButton(
                stringResource(R.string.editor_publish),
                StudioGlyph.Community,
                enabled,
                publish,
                Modifier.testTag("publish-saved-design")
            )
        }
        EditorImportMenu(enabled, importImage, importDesign)
        exportMenu()
    }
}

@Composable
internal fun EditorToolButton(
    label: String,
    glyph: StudioGlyph,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    menu: Boolean = false,
    accent: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.widthIn(min = 88.dp),
        shape = editorActionShape,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        border = BorderStroke(1.dp, colors.outlineVariant),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (accent && enabled) {
                colors.primaryContainer
            } else {
                colors.surfaceContainerLow
            },
            contentColor = if (accent) colors.onPrimaryContainer else colors.onSurface
        )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            StudioVectorIcon(glyph.drawable, 18.dp)
            Text(label, style = MaterialTheme.typography.labelMedium)
            if (menu) StudioVectorIcon(R.drawable.ic_action_chevron_down, 12.dp)
        }
    }
}

@Composable
internal fun EditorPreviewActions(
    canPreview: Boolean,
    preview: () -> Unit,
    previewSeconds: Int,
    cancelPreview: () -> Unit
) {
    FilledTonalButton(
        onClick = if (previewSeconds > 0) cancelPreview else preview,
        enabled = previewSeconds > 0 || canPreview,
        modifier = Modifier.testTag(
            if (previewSeconds > 0) "cancel-preview" else "preview-design"
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
    ) {
        ActionGlyph(StudioGlyph.Preview)
        Spacer(Modifier.width(4.dp))
        Text(
            if (previewSeconds > 0) {
                stringResource(R.string.editor_try_cancel, previewSeconds)
            } else {
                stringResource(R.string.editor_try_it)
            }
        )
    }
}

@Composable
private fun EditorImportMenu(enabled: Boolean, importImage: () -> Unit, importDesign: () -> Unit) {
    var importMenu by remember { mutableStateOf(false) }
    Box {
        EditorToolButton(
            label = stringResource(R.string.ui_import),
            glyph = StudioGlyph.Import,
            enabled = enabled,
            onClick = { importMenu = true },
            modifier = Modifier.testTag("editor-import"),
            menu = true
        )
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
