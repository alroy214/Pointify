package com.alroy.pointify

import androidx.compose.ui.res.stringResource

import android.content.Intent
import android.content.ClipData
import androidx.core.content.FileProvider
import java.io.File
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import androidx.activity.compose.BackHandler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alroy.pointify.core.*
import com.alroy.pointify.core.Shape as PointerShape
import com.alroy.pointify.engine.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.roundToInt

@Composable internal fun StudioSection(title:String,subtitle:String,open:()->Unit,reset:(()->Unit)?=null,content:@Composable ColumnScope.()->Unit) {
    Card(shape=panelShape,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow),modifier=Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick=open),
                verticalAlignment=Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
                    Text(subtitle,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if(reset!=null) ResetButton(title,reset)
                ExpandButton(title,open)
            }
            MiniDivider()
            content()
        }
    }
}
@Composable internal fun MiniDivider() { HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=.65f)) }
@Composable
internal fun SectionLink(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    icon: StudioGlyph
) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val glyphColor = if (icon == StudioGlyph.ShieldAlert) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant
        CompositionLocalProvider(LocalContentColor provides glyphColor) { ActionGlyph(icon) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
            Text(title,style=MaterialTheme.typography.titleMedium)
            Text(subtitle,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(
            painter = androidx.compose.ui.res.painterResource(R.drawable.ic_chevron_end),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp)
        )
    }
}
@Composable internal fun PointerGrid(entries:List<SavedPointer>,columns:Int,images:LocalImages,favorites:Set<String>,choose:(SavedPointer)->Unit,favorite:(SavedPointer)->Unit,markEnd:Boolean=false,actions:DesignActions?=null) {
    Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
        val rows=entries.chunked(columns)
        rows.forEachIndexed { index,row ->
            val isEnd=index==rows.lastIndex && markEnd
            Row(modifier=if(isEnd) Modifier.fillMaxWidth().testTag("studio-detail-end") else Modifier,
                horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.Top) {
                row.forEach { p -> key(p.id) { PointerTile(p,images,p.id in favorites,{choose(p)},{favorite(p)},Modifier.weight(1f),actions?.takeIf { p.id in it.ids }) } }
                repeat(columns-row.size){Spacer(Modifier.weight(1f))}
            }
        }
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ExpandButton(section:String,open:()->Unit) {
    val expandDescription = stringResource(R.string.a11y_expand_section, section)
    TooltipBox(positionProvider=TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip={PlainTooltip { Text(stringResource(R.string.ui_expand)) }},state=rememberTooltipState()) {
        IconButton(onClick=open,modifier=Modifier.semantics { contentDescription=expandDescription }) {
            val color=LocalContentColor.current
            Canvas(Modifier.size(24.dp)) {
                val w=size.width; val h=size.height
                val p=Path().apply {
                    moveTo(w*.58f,h*.16f);lineTo(w*.84f,h*.16f);lineTo(w*.84f,h*.42f)
                    moveTo(w*.84f,h*.16f);lineTo(w*.56f,h*.44f)
                    moveTo(w*.42f,h*.84f);lineTo(w*.16f,h*.84f);lineTo(w*.16f,h*.58f)
                    moveTo(w*.16f,h*.84f);lineTo(w*.44f,h*.56f)
                }
                drawPath(p,color,style=Stroke(width=2.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round))
            }
        }
    }
}

@Composable internal fun ConfirmDefaultsDialog(section:String,dismiss:()->Unit,reset:()->Unit) {
    AlertDialog(onDismissRequest=dismiss,
        title={Text(stringResource(R.string.ui_restore_defaults))},
        text={Text(stringResource(R.string.dialog_reset_section_body, section))},
        confirmButton={TextButton(onClick={dismiss();reset()}){Text(stringResource(R.string.ui_restore_defaults_f21743c4))}},
        dismissButton={TextButton(onClick=dismiss){Text(stringResource(R.string.ui_cancel))}})
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ResetButton(section:String,reset:()->Unit) {
    val resetDescription = stringResource(R.string.a11y_reset_section, section)
    var confirm by remember { mutableStateOf(false) }
    TooltipBox(positionProvider=TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip={PlainTooltip { Text(stringResource(R.string.ui_restore_defaults_f21743c4)) }},state=rememberTooltipState()) {
        IconButton(onClick={confirm=true},
            modifier=Modifier.semantics { contentDescription=resetDescription }) {
            val color=LocalContentColor.current
            Canvas(Modifier.size(20.dp)) {
                val u=size.width/24f
                val p=Path().apply {
                    moveTo(17.65f*u,6.35f*u)
                    cubicTo(16.2f*u,4.9f*u,14.21f*u,4*u,12*u,4*u)
                    cubicTo(7.58f*u,4*u,4*u,7.58f*u,4*u,12*u)
                    cubicTo(4*u,16.42f*u,7.58f*u,20*u,12*u,20*u)
                    cubicTo(15.73f*u,20*u,18.84f*u,17.45f*u,19.73f*u,14*u)
                    lineTo(17.65f*u,14*u)
                    cubicTo(16.83f*u,16.33f*u,14.61f*u,18*u,12*u,18*u)
                    cubicTo(8.69f*u,18*u,6*u,15.31f*u,6*u,12*u)
                    cubicTo(6*u,8.69f*u,8.69f*u,6*u,12*u,6*u)
                    cubicTo(13.66f*u,6*u,15.14f*u,6.69f*u,16.22f*u,7.78f*u)
                    lineTo(13*u,11*u);lineTo(20*u,11*u);lineTo(20*u,4*u);close()
                }
                drawPath(p,color)
            }
        }
    }
    if(confirm) ConfirmDefaultsDialog(section,{confirm=false},reset)
}

@Composable internal fun SectionTitle(eyebrow:String,title:String,body:String) { Column(verticalArrangement=Arrangement.spacedBy(6.dp)){Text(eyebrow,color=MaterialTheme.colorScheme.primary,fontSize=12.sp,fontWeight=FontWeight.Bold,letterSpacing=2.sp);Text(title,style=MaterialTheme.typography.displaySmall,fontWeight=FontWeight.SemiBold,letterSpacing=(-1).sp);Text(body,style=MaterialTheme.typography.bodyLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)} }
@Composable internal fun Panel(title:String,reset:(()->Unit)?=null,modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit) {
    Card(shape=panelShape,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow),modifier=modifier.fillMaxWidth()){
        Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            if(reset==null) Text(title,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
            else Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text(title,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
                ResetButton(title,reset)
            }
            content()
        }
    }
}
@Composable internal fun FeaturePanel(title:String,subtitle:String,body:String) { Panel(title){Text(subtitle,color=MaterialTheme.colorScheme.primary,fontWeight=FontWeight.SemiBold);Text(body,color=MaterialTheme.colorScheme.onSurfaceVariant)} }
@Composable internal fun Hero(d:PointerDesign,images:LocalImages,wide:Boolean,labelTag:String?=null) { Card(shape=panelShape,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow),modifier=Modifier.fillMaxWidth()) { Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) { Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){Text(stringResource(R.string.ui_preview),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f))};Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){listOf(Color(0xfff3f4f6),Color(0xff202124)).forEachIndexed { i,bg -> Box(Modifier.weight(1f).height(if(wide) 232.dp else 170.dp).clip(RoundedCornerShape(20.dp)).background(bg),contentAlignment=Alignment.Center){Canvas(Modifier.matchParentSize()){val step=24.dp.toPx();var x=step/2;while(x<size.width){var y=step/2;while(y<size.height){drawCircle(if(i==0)Color(0xffe0e2e5) else Color(0xff333438),radius=.8.dp.toPx(),center=Offset(x,y));y+=step};x+=step}};PointerPreview(d,images,Modifier.size(if(wide)128.dp else 104.dp));Text(if(i==0)stringResource(R.string.ui_light) else stringResource(R.string.ui_dark),Modifier.align(Alignment.BottomStart).padding(12.dp),color=if(i==0)Color(0xff546175) else Color(0xffc0c9da),fontSize=10.sp,letterSpacing=1.sp)}}};Text(if(d.imageId==null) stringResource(R.string.ui_pointer_size_summary, d.shape.displayLabel(), d.sizeDp.roundToInt()) else stringResource(R.string.ui_imported_size_summary, d.sizeDp.roundToInt()),Modifier.padding(horizontal=6.dp).then(if(labelTag!=null) Modifier.testTag(labelTag) else Modifier),style=MaterialTheme.typography.labelLarge)} } }
@Composable internal fun PointerPreview(d:PointerDesign,images:LocalImages,modifier:Modifier) { val bmp by produceState<ImageBitmap?>(null,d,images){value=withContext(Dispatchers.Default){runCatching{PointerRenderer.render(d,3f,images.get(d.imageId)).bitmap.asImageBitmap()}.getOrNull()}};val preview=bmp;if(preview!=null)Image(preview,stringResource(R.string.a11y_pointer_preview),modifier) else Box(modifier,contentAlignment=Alignment.Center){Text(stringResource(R.string.ui_image_missing),style=MaterialTheme.typography.bodySmall)} }
@Composable private fun PointerTile(p:SavedPointer,images:LocalImages,fav:Boolean,onChoose:()->Unit,onFavorite:()->Unit,modifier:Modifier,actions:DesignActions?=null) {
    val chooseDescription = stringResource(R.string.a11y_choose_design, p.name)
    val actionsDescription = stringResource(R.string.a11y_design_actions, p.name)
    val favoriteDescription = if (fav) stringResource(R.string.a11y_remove_favorite, p.name) else stringResource(R.string.a11y_add_favorite, p.name)
    var menuOpen by remember { mutableStateOf(false) }
    OutlinedCard(modifier=modifier,shape=RoundedCornerShape(22.dp),colors=CardDefaults.outlinedCardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Box(Modifier.fillMaxWidth().height(108.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerLowest)) {
                Box(Modifier.matchParentSize().clickable(onClick=onChoose).semantics{contentDescription=chooseDescription},contentAlignment=Alignment.Center) {
                    PointerPreview(p.design,images,Modifier.size(66.dp))
                }
                if(actions!=null) Box(Modifier.align(Alignment.TopEnd).padding(2.dp)) {
                    FilledTonalIconButton(onClick={menuOpen=true},enabled=actions.enabled,
                        colors=IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor=MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor=MaterialTheme.colorScheme.onSurfaceVariant),
                        modifier=Modifier.semantics{contentDescription=actionsDescription}) {
                        val color=LocalContentColor.current
                        Canvas(Modifier.size(24.dp)) {
                            for(y in listOf(.25f,.5f,.75f)) drawCircle(color,radius=1.8.dp.toPx(),center=Offset(size.width*.5f,size.height*y))
                        }
                    }
                    DropdownMenu(expanded=menuOpen,onDismissRequest={menuOpen=false}) {
                        DropdownMenuItem(text={Text(stringResource(R.string.ui_export))},leadingIcon={ActionGlyph(StudioGlyph.Export)},onClick={menuOpen=false;actions.export(p)})
                        DropdownMenuItem(text={Text(stringResource(R.string.ui_share))},leadingIcon={ActionGlyph(StudioGlyph.Share)},onClick={menuOpen=false;actions.share(p)})
                        MiniDivider()
                        DropdownMenuItem(text={Text(stringResource(R.string.ui_remove),color=MaterialTheme.colorScheme.error)},leadingIcon={CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.error){ActionGlyph(StudioGlyph.Remove)}},onClick={menuOpen=false;actions.remove(p)})
                    }
                }
            }
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(p.name,Modifier.weight(1f).clickable(onClick=onChoose),style=MaterialTheme.typography.titleSmall,maxLines=1)
                IconButton(onClick=onFavorite,modifier=Modifier.semantics{contentDescription=favoriteDescription}) {
                    Text(if(fav)"♥" else "♡",color=MaterialTheme.colorScheme.primary,fontSize=24.sp)
                }
            }
        }
    }
}
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun EditorControls(d:PointerDesign,onEdit:(PointerDesign)->Unit,modifier:Modifier=Modifier) { Column(modifier,verticalArrangement=Arrangement.spacedBy(16.dp)){Panel(stringResource(R.string.ui_shape),reset={onEdit(d.withShape(StudioState().draft.shape))}) {FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){PointerShape.entries.forEach { s -> FilterChip(selected=d.imageId==null&&d.shape==s,onClick={onEdit(d.withShape(s))},label={Text(s.displayLabel())})}}};if(d.imageId==null)Panel(stringResource(R.string.ui_color_outline),reset={val default=StudioState().draft;onEdit(d.copy(fill=default.fill,outline=default.outline,strokeDp=default.strokeDp))}){ColorPicker(stringResource(R.string.ui_fill),d.fill){onEdit(d.copy(fill=it))};ColorPicker(stringResource(R.string.ui_outline),d.outline){onEdit(d.copy(outline=it))};ValueSlider(stringResource(R.string.ui_outline_width),d.strokeDp,PointerLimits.STROKE," dp"){onEdit(d.copy(strokeDp=it))}};Panel(stringResource(R.string.ui_size_visibility),reset={onEdit(d.copy(sizeDp=PointerLimits.DEFAULT_SIZE_DP,opacity=PointerLimits.MAX_OPACITY))}){ValueSlider(stringResource(R.string.ui_size),d.sizeDp,PointerLimits.SIZE," dp"){onEdit(d.copy(sizeDp=it))};ValueSlider(stringResource(R.string.ui_transparency),(1f-d.opacity)*100,PointerLimits.TRANSPARENCY_PERCENT,"%"){onEdit(d.copy(opacity=1f-it/100))}}} }
@Composable internal fun ValueSlider(label:String,value:Float,range:ClosedFloatingPointRange<Float>,suffix:String,change:(Float)->Unit) { Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text(label,Modifier.weight(1f));Text(if(suffix==" dp"&&range.endInclusive==4f)"${(value*10).roundToInt()/10f}$suffix" else "${value.roundToInt()}$suffix",color=MaterialTheme.colorScheme.primary,fontWeight=FontWeight.Medium)};Slider(value=value,onValueChange=change,valueRange=range,modifier=Modifier.semantics{contentDescription=label}) }
@Composable internal fun ColorPicker(label:String,value:Int,onChange:(Int)->Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick={open=true},modifier=Modifier.fillMaxWidth()) {
        Box(Modifier.size(28.dp).clip(CircleShape).background(Color(value)).border(1.dp,MaterialTheme.colorScheme.outline,CircleShape))
        Spacer(Modifier.width(12.dp))
        Text(label,Modifier.weight(1f))
        Text("#"+String.format("%06X",value and 0xffffff))
    }
    if(open) ColorDialog(label,value,{open=false},{onChange(it);open=false})
}

@OptIn(ExperimentalLayoutApi::class,ExperimentalFoundationApi::class)
@Composable internal fun ColorDialog(label:String,value:Int,dismiss:()->Unit,choose:(Int)->Unit,reset:(()->Unit)?=null) {
    val personal=LocalPersonalPalette.current
    val hueDescription = stringResource(R.string.a11y_hue_saturation)
    val brightnessDescription = stringResource(R.string.a11y_brightness)
    val selectedDescription = stringResource(R.string.a11y_selected_color)
    val originalDescription = stringResource(R.string.a11y_original_color)
    val saveColorDescription = stringResource(R.string.a11y_save_color)
    var confirmDefault by remember { mutableStateOf(false) }
    val initial=remember(value) { FloatArray(3).also { android.graphics.Color.colorToHSV(value,it) } }
    var hue by remember { mutableFloatStateOf(initial[0]) }
    var sat by remember { mutableFloatStateOf(initial[1]) }
    var brightness by remember { mutableFloatStateOf(initial[2]) }
    var hex by remember { mutableStateOf(String.format("%06X",value and 0xffffff)) }
    var red by remember { mutableStateOf(((value shr 16) and 255).toString()) }
    var green by remember { mutableStateOf(((value shr 8) and 255).toString()) }
    var blue by remember { mutableStateOf((value and 255).toString()) }
    fun update(h:Float,s:Float,v:Float) {
        hue=h; sat=s; brightness=v
        val color=android.graphics.Color.HSVToColor(floatArrayOf(h,s,v))
        hex=String.format("%06X",color and 0xffffff)
        red=((color shr 16) and 255).toString()
        green=((color shr 8) and 255).toString()
        blue=(color and 255).toString()
    }
    fun setColor(color:Int) {
        val hsv=FloatArray(3);android.graphics.Color.colorToHSV(color,hsv)
        update(if(hsv[1]==0f) hue else hsv[0],hsv[1],hsv[2])
    }
    fun editRgb(index:Int,input:String) {
        if(!input.matches(Regex("[0-9]{0,3}"))) return
        when(index){0->red=input;1->green=input;else->blue=input}
        val r=red.toIntOrNull();val g=green.toIntOrNull();val b=blue.toIntOrNull()
        if(r!=null&&g!=null&&b!=null&&r in 0..255&&g in 0..255&&b in 0..255) setColor(android.graphics.Color.rgb(r,g,b))
    }
    val chosen=Color.hsv(hue,sat,brightness)
    val valid=hex.matches(Regex("[0-9a-fA-F]{6}"))&&listOf(red,green,blue).all{(it.toIntOrNull() ?: -1) in 0..255}
    val palette=listOf(0xffffffff,0xffcbd5e1,0xff64748b,0xff0f172a,0xfff43f5e,0xfffb7185,0xfff97316,0xfffbbf24,0xffa3e635,0xff22c55e,0xff14b8a6,0xff06b6d4,0xff38bdf8,0xff3b82f6,0xff6366f1,0xff8b5cf6,0xffa855f7,0xffd946ef,0xffec4899,0xfff5d0fe).map{it.toInt()}
    val rgb=chosen.toArgb()
    AlertDialog(onDismissRequest=dismiss,title={Text(stringResource(R.string.dialog_color_title, label))},text={
        Column(Modifier.heightIn(max=560.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            val setPoint: (Float,Float)->Unit={x,y->update((x.coerceIn(0f,1f)*359.99f),1f-y.coerceIn(0f,1f),brightness)}
            val pointHandler by rememberUpdatedState(setPoint)
            val brightnessHandler by rememberUpdatedState<(Float)->Unit>({ y->update(hue,sat,1f-y.coerceIn(0f,1f)) })
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Canvas(Modifier.weight(1f).height(180.dp).clip(RoundedCornerShape(14.dp))
                    .pointerInput(Unit) { detectTapGestures { p->pointHandler(p.x/size.width,p.y/size.height) } }
                    .pointerInput(Unit) { detectDragGestures { change,_->pointHandler(change.position.x/size.width,change.position.y/size.height);change.consume() } }
                    .semantics { contentDescription=hueDescription }) {
                    drawRect(Brush.horizontalGradient((0..6).map{Color.hsv((it*60f)%360f,1f,1f)}))
                    drawRect(Brush.verticalGradient(listOf(Color.Transparent,Color.White)))
                    val point=Offset(hue/359.99f*size.width,(1f-sat)*size.height)
                    drawCircle(Color.Black,8.dp.toPx(),point,style=Stroke(4.dp.toPx()))
                    drawCircle(Color.White,8.dp.toPx(),point,style=Stroke(2.dp.toPx()))
                }
                Canvas(Modifier.width(36.dp).height(180.dp).clip(RoundedCornerShape(10.dp))
                    .pointerInput(Unit) { detectTapGestures { p->brightnessHandler(p.y/size.height) } }
                    .pointerInput(Unit) { detectDragGestures { change,_->brightnessHandler(change.position.y/size.height);change.consume() } }
                    .semantics { contentDescription=brightnessDescription }) {
                    drawRect(Brush.verticalGradient(listOf(Color.hsv(hue,sat,1f),Color.Black)))
                    val y=(1f-brightness)*size.height
                    drawLine(Color.Black,Offset(0f,y),Offset(size.width,y),strokeWidth=5.dp.toPx())
                    drawLine(Color.White,Offset(0f,y),Offset(size.width,y),strokeWidth=2.dp.toPx())
                }
                Column(Modifier.width(42.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.fillMaxWidth().height(83.dp).clip(RoundedCornerShape(10.dp)).background(chosen).border(1.dp,MaterialTheme.colorScheme.outline,RoundedCornerShape(10.dp)).semantics{contentDescription=selectedDescription})
                    Box(Modifier.fillMaxWidth().height(83.dp).clip(RoundedCornerShape(10.dp)).background(Color(value)).border(1.dp,MaterialTheme.colorScheme.outline,RoundedCornerShape(10.dp)).clickable{setColor(value)}.semantics{contentDescription=originalDescription})
                }
            }
            OutlinedTextField(value=hex,onValueChange={ input->
                val next=input.removePrefix("#").take(6)
                if(next.matches(Regex("[0-9a-fA-F]*"))) {hex=next;if(next.length==6)setColor((0xff000000L or next.toLong(16)).toInt())}
            },label={Text(stringResource(R.string.ui_hex))},prefix={Text("#")},singleLine=true,isError=!hex.matches(Regex("[0-9a-fA-F]{6}")),modifier=Modifier.fillMaxWidth())
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                listOf(red,green,blue).forEachIndexed { i,channel ->
                    OutlinedTextField(value=channel,onValueChange={editRgb(i,it)},label={Text(listOf("R","G","B")[i])},
                        singleLine=true,isError=(channel.toIntOrNull() ?: -1) !in 0..255,modifier=Modifier.weight(1f),
                        keyboardOptions=KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Number))
                }
            }
            Text(stringResource(R.string.ui_preset_colors),style=MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                palette.forEach { color->Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Color(color))
                    .border(if(color==rgb)3.dp else 1.dp,if(color==rgb)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,RoundedCornerShape(10.dp))
                    .clickable{setColor(color)}.semantics{contentDescription="Color #"+String.format("%06X",color and 0xffffff)}) }
            }
            Text(stringResource(R.string.ui_my_colors),style=MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                personal.colors.forEach { color->Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Color(color))
                    .border(if(color==rgb)3.dp else 1.dp,if(color==rgb)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,RoundedCornerShape(10.dp))
                    .combinedClickable(onClick={setColor(color)},onLongClick={personal.remove(color)},onLongClickLabel=stringResource(R.string.a11y_remove_saved_color))
                    .semantics{contentDescription="Saved color #"+String.format("%06X",color and 0xffffff)}) }
                OutlinedButton(onClick={personal.add(rgb)},enabled=valid&&rgb !in personal.colors,contentPadding=PaddingValues(0.dp),modifier=Modifier.size(40.dp)) { Text("+",fontSize=22.sp,modifier=Modifier.semantics{contentDescription=saveColorDescription}) }
            }
            if(personal.colors.isNotEmpty()) Text(stringResource(R.string.ui_hold_a_saved_color_to_remove_it),style=MaterialTheme.typography.bodySmall)
            if(reset!=null)TextButton(onClick={confirmDefault=true}){Text(stringResource(R.string.ui_use_default))}
        }
    },confirmButton={TextButton(enabled=valid,onClick={choose((0xff000000L or hex.toLong(16)).toInt())}){Text(stringResource(R.string.ui_apply_color))}},dismissButton={TextButton(onClick=dismiss){Text(stringResource(R.string.ui_cancel))}})
    if(confirmDefault && reset!=null) ConfirmDefaultsDialog(stringResource(R.string.dialog_color_title, label),{confirmDefault=false},reset)
}
@Composable internal fun Precision(d:PointerDesign,images:LocalImages,onEdit:(PointerDesign)->Unit,modifier:Modifier=Modifier){Panel(stringResource(R.string.ui_click_point),reset={onEdit(d.resetHotspot())},modifier=modifier){Text(stringResource(R.string.ui_move_the_target_to_the_exact_click_location),color=MaterialTheme.colorScheme.onSurfaceVariant);Box(Modifier.size(150.dp).align(Alignment.CenterHorizontally).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceContainerLowest),contentAlignment=Alignment.Center){PointerPreview(d,images,Modifier.fillMaxSize());Canvas(Modifier.fillMaxSize()){val p=Offset(size.width*d.hotspotX,size.height*d.hotspotY);drawCircle(Color.White,7.dp.toPx(),p);drawCircle(Color(0xffd23b57),4.dp.toPx(),p)}};CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) { ValueSlider(stringResource(R.string.ui_horizontal),d.hotspotX*100,PointerLimits.HOTSPOT_PERCENT,"%"){onEdit(d.copy(hotspotX=it/100))} };ValueSlider(stringResource(R.string.ui_vertical),d.hotspotY*100,PointerLimits.HOTSPOT_PERCENT,"%"){onEdit(d.copy(hotspotY=it/100))}} }
@Composable
internal fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        // The parent owns the single toggle action and accessibility state.
        Switch(checked = checked, onCheckedChange = null)
    }
}
