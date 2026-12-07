package com.alroy.pointify

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.SavedPointer

internal data class DesignActions(val ids:Set<String>,val enabled:Boolean,
    val export:(SavedPointer)->Unit,val share:(SavedPointer)->Unit,val remove:(SavedPointer)->Unit)

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun DesignSaveActions(hasSavedDesign:Boolean,enabled:Boolean,save:()->Unit,saveNew:()->Unit,canApply:Boolean,apply:()->Unit) {
    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
        FilledTonalButton(onClick=apply,enabled=canApply,modifier=Modifier.testTag("apply-design")) {
            ActionGlyph(StudioGlyph.Apply); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.ui_apply))
        }
        if(hasSavedDesign) Button(onClick=save,enabled=enabled,modifier=Modifier.testTag("save-design")) {
            DesignSaveIcon(false); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.ui_save))
        }
        if(hasSavedDesign) OutlinedButton(onClick=saveNew,enabled=enabled,modifier=Modifier.testTag("save-new-design")) {
            DesignSaveIcon(true); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.ui_save_as_new))
        } else Button(onClick=saveNew,enabled=enabled,modifier=Modifier.testTag("save-new-design")) {
            DesignSaveIcon(true); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.ui_save_as_new))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun EditorFileActions(profile:SavedPointer?,actions:DesignActions,canPreview:Boolean,preview:()->Unit,previewSeconds:Int,cancelPreview:()->Unit,importImage:()->Unit,importDesign:()->Unit) {
    var importMenu by remember { mutableStateOf(false) }
    FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp),verticalArrangement=Arrangement.spacedBy(0.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick=preview,enabled=canPreview,modifier=Modifier.testTag("preview-design")) {
                ActionGlyph(StudioGlyph.Preview); Spacer(Modifier.width(6.dp)); Text(if(previewSeconds>0) stringResource(R.string.ui_preview_1_ds, previewSeconds) else stringResource(R.string.ui_preview))
            }
            if(previewSeconds>0) TextButton(onClick=cancelPreview,modifier=Modifier.testTag("cancel-preview")) {
                Text(stringResource(R.string.ui_cancel))
            }
        }
        Box {
            TextButton(onClick={importMenu=true},enabled=actions.enabled,modifier=Modifier.testTag("editor-import")) {
                ActionGlyph(StudioGlyph.Import); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.ui_import))
            }
            DropdownMenu(expanded=importMenu,onDismissRequest={importMenu=false}) {
                DropdownMenuItem(text={Text(stringResource(R.string.ui_import_image))},leadingIcon={ActionGlyph(StudioGlyph.Image)},onClick={importMenu=false;importImage()})
                DropdownMenuItem(text={Text(stringResource(R.string.ui_import_design))},leadingIcon={ActionGlyph(StudioGlyph.Import)},onClick={importMenu=false;importDesign()})
            }
        }
        if (actions.enabled && profile != null) {
            TextButton(onClick={actions.export(profile)},modifier=Modifier.testTag("editor-export")) {
                ActionGlyph(StudioGlyph.Export); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.ui_export))
            }
            TextButton(onClick={actions.share(profile)},modifier=Modifier.testTag("editor-share")) {
                ActionGlyph(StudioGlyph.Share); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.ui_share))
            }
            TextButton(onClick={actions.remove(profile)},modifier=Modifier.testTag("editor-remove"),
                colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.error)) {
                ActionGlyph(StudioGlyph.Remove); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.ui_remove))
            }
        }
    }
}

@Composable private fun DesignSaveIcon(isNew:Boolean) {
    val color=LocalContentColor.current
    Canvas(Modifier.size(18.dp)) {
        val w=size.width; val h=size.height
        val stroke=Stroke(width=1.6.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round)
        val path=Path().apply {
            moveTo(w*.12f,h*.12f); lineTo(w*.69f,h*.12f); lineTo(w*.88f,h*.31f)
            if(isNew) { lineTo(w*.88f,h*.49f); moveTo(w*.49f,h*.88f) } else lineTo(w*.88f,h*.88f)
            lineTo(w*.12f,h*.88f); lineTo(w*.12f,h*.12f)
        }
        drawPath(path,color,style=stroke)
        drawRect(color,Offset(w*.29f,h*.12f),Size(w*.31f,h*.28f),style=stroke)
        if(isNew) {
            drawLine(color,Offset(w*.62f,h*.72f),Offset(w*.98f,h*.72f),stroke.width,StrokeCap.Round)
            drawLine(color,Offset(w*.80f,h*.54f),Offset(w*.80f,h*.90f),stroke.width,StrokeCap.Round)
        } else drawRect(color,Offset(w*.29f,h*.57f),Size(w*.42f,h*.31f),style=stroke)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun DesignImportActions(enabled:Boolean,importImage:()->Unit,importDesign:()->Unit) {
    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick=importImage,enabled=enabled,modifier=Modifier.testTag("import-image")) { ActionGlyph(StudioGlyph.Image); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.ui_import_image)) }
        OutlinedButton(onClick=importDesign,enabled=enabled,modifier=Modifier.testTag("import-design")) { ActionGlyph(StudioGlyph.Import); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.ui_import_design)) }
    }
}

