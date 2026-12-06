package com.alroy.pointify

import android.os.Bundle
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Density
import com.alroy.pointify.core.*
import com.alroy.pointify.core.Shape as PointerShape
import com.alroy.pointify.engine.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val engine = SamsungEngine()
        val store = StudioStore(applicationContext)
        val images = LocalImages(applicationContext)
        setContent {
            val state by produceState<StudioState?>(null, store) { store.states.collect { value = it } }
            val dark = when(state?.theme) { ThemeMode.Light -> false; ThemeMode.Dark -> true; else -> isSystemInDarkTheme() }
            val scheme = if(state?.dynamic == true) {
                if(dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
            } else if(dark) darkColorScheme(primary=Color(0xffaac7ff),onPrimary=Color(0xff0a305f),primaryContainer=Color(0xff244777),onPrimaryContainer=Color(0xffd6e3ff),secondary=Color(0xffbcc7db),onSecondary=Color(0xff283141),secondaryContainer=Color(0xff3e4859),onSecondaryContainer=Color(0xffd8e3f7),background=Color(0xff14161a),surface=Color(0xff14161a),onSurface=Color(0xffe3e2e7),onBackground=Color(0xffe3e2e7),surfaceContainerLowest=Color(0xff0f1014),surfaceContainerLow=Color(0xff1c1e23),surfaceContainer=Color(0xff212329),surfaceContainerHigh=Color(0xff2b2d33),surfaceContainerHighest=Color(0xff36383e),surfaceTint=Color(0xffaac7ff))
            else lightColorScheme(primary=Color(0xff365f9d),onPrimary=Color.White,primaryContainer=Color(0xffd6e3ff),onPrimaryContainer=Color(0xff102f5b),secondary=Color(0xff545f71),onSecondary=Color.White,secondaryContainer=Color(0xffd8e3f7),onSecondaryContainer=Color(0xff1c2636),background=Color(0xfff9f9fc),surface=Color(0xfff9f9fc),onSurface=Color(0xff191b20),onBackground=Color(0xff191b20),surfaceContainerLowest=Color.White,surfaceContainerLow=Color(0xfff1f2f6),surfaceContainer=Color(0xffeceef2),surfaceContainerHigh=Color(0xffe6e8ed),surfaceContainerHighest=Color(0xffe1e3e8),surfaceTint=Color(0xff365f9d))
            val appearance = state?.appearance ?: Appearance()
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density * appearance.uiScale, density.fontScale * appearance.textScale),
                LocalAppearance provides appearance
            ) {
                MaterialTheme(colorScheme = customizedColors(scheme, appearance)) {
                    Surface(Modifier.fillMaxSize()) { state?.let { Studio(it,store,images,engine) } ?: Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) { CircularProgressIndicator() } }
                }
            }
        }
    }
}

private enum class Screen(val title:String) { Home("Home"), Library("Pointers"), Editor("Customize"), Settings("Settings") }
private data class DisplaySpec(val id:Int,val name:String,val density:Float)
private val LocalAppearance = compositionLocalOf { Appearance() }
private val panelShape: RoundedCornerShape
    @Composable get() = RoundedCornerShape(if (LocalAppearance.current.roundedPanels) 28.dp else 0.dp)
private fun displaySpecs(context:android.content.Context,dm:DisplayManager):List<DisplaySpec> = dm.displays.mapNotNull { display ->
    runCatching { DisplaySpec(display.displayId,display.name,context.createDisplayContext(display).resources.displayMetrics.density) }.getOrNull()
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable private fun Studio(state:StudioState, store:StudioStore, images:LocalImages, engine:PointerEngine) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var screen by rememberSaveable { mutableStateOf(Screen.Home.name) }
    val page=Screen.valueOf(screen)
    var draft by remember { mutableStateOf(state.draft) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var engineError by remember { mutableStateOf<String?>(null) }
    var scale by remember { mutableFloatStateOf(state.externalScale) }
    var saveDialog by remember { mutableStateOf(false) }
    var about by remember { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("All") }
    val dm=remember { requireNotNull(context.getSystemService(DisplayManager::class.java)) }
    var displays by remember { mutableStateOf(displaySpecs(context,dm)) }
    DisposableEffect(dm) {
        val listener=object:DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId:Int) { displays=displaySpecs(context,dm) }
            override fun onDisplayRemoved(displayId:Int) { displays=displaySpecs(context,dm) }
            override fun onDisplayChanged(displayId:Int) { displays=displaySpecs(context,dm) }
        }
        dm.registerDisplayListener(listener,Handler(Looper.getMainLooper())); onDispose { dm.unregisterDisplayListener(listener) }
    }
    val target = displays.firstOrNull { it.id == state.densityDisplay }
    val currentDisplay = LocalView.current.display
    val external = (target?.id ?: currentDisplay?.displayId ?: Display.DEFAULT_DISPLAY) != Display.DEFAULT_DISPLAY
    val density = target?.density ?: context.resources.displayMetrics.density
    val pointerDensity = PointerRenderer.effectiveDensity(density, external, scale)
    fun edit(d:PointerDesign) { draft=d.validated(); val snapshot=draft; scope.launch { store.change { it.copy(draft=snapshot) } } }
    fun apply() {
        if(busy || !engine.available) return
        val snapshot=draft; busy=true
        android.util.Log.i("Pointify", "Apply: display=${target?.id ?: currentDisplay?.displayId} name=${target?.name ?: currentDisplay?.name} external=$external density=$density factor=$scale bitmapPx=${PointerRenderer.pixelSize(snapshot,pointerDensity)} mode=${currentDisplay?.mode?.physicalWidth}x${currentDisplay?.mode?.physicalHeight}")
        scope.launch {
            try {
                when(val result=PointerRequests.apply(PointerRequest(snapshot,pointerDensity),store,images,engine)) {
                    EngineResult.Submitted -> { engineError=null; status="Pointer request sent" }
                    is EngineResult.Failed -> engineError="Could not apply the pointer. ${result.reason}"
                }
            } catch(e:kotlinx.coroutines.CancellationException) { throw e }
            catch(e:Exception) { engineError="Could not apply the pointer. ${e.message ?: e.javaClass.simpleName}" } finally { busy=false }
        }
    }
    fun restore() {
        if(busy) return; busy=true
        scope.launch { try { when(val r=PointerRequests.restore(store,engine)) {
            EngineResult.Submitted -> { engineError=null; status="System default requested." }
            is EngineResult.Failed -> engineError="Could not restore the pointer. ${r.reason}"
        } } catch(e:kotlinx.coroutines.CancellationException) { throw e }
        catch(e:Exception) { engineError="Could not restore the pointer. ${e.javaClass.simpleName}" } finally { busy=false } }
    }
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> if(uri!=null && !busy) {
        busy=true; scope.launch { try { val id=withContext(Dispatchers.IO) { images.import(uri) }; edit(draft.copy(imageId=id,hotspotX=.5f,hotspotY=.5f)); screen=Screen.Editor.name; status="Image imported. Adjust the click point before applying." } catch(e:Exception) { status=e.message ?: "Unable to import image" } finally { busy=false } }
    } }
    val snack=remember { SnackbarHostState() }
    LaunchedEffect(status) { status?.let { snack.showSnackbar(it); status=null } }
    val nav:@Composable (Boolean)->Unit = { rail ->
        if(rail) NavigationRail(modifier=Modifier.fillMaxHeight(),header={ Box(Modifier.padding(vertical=20.dp)) { BrandMark() } }) {
            Screen.entries.forEach { s -> NavigationRailItem(selected=page==s,onClick={screen=s.name},icon={ NavGlyph(s) },label={Text(s.title)}) }
        } else NavigationBar { Screen.entries.forEach { s -> NavigationBarItem(selected=page==s,onClick={screen=s.name},icon={NavGlyph(s)},label={Text(s.title)}) } }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide=maxWidth>=720.dp
        val rail = wide && !state.appearance.bottomNavigation
        val compact = state.appearance.compact
        Row(Modifier.fillMaxSize()) {
            if(rail) nav(true)
            Scaffold(modifier=Modifier.weight(1f),snackbarHost={SnackbarHost(snack)},topBar={ CenterAlignedTopAppBar(title={ Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) { if(!rail) BrandMark(); Text("Pointify",fontWeight=FontWeight.Bold) } }) },bottomBar={if(!rail) nav(false)}) { inset ->
                key(page) {
                    Column(Modifier.fillMaxSize().padding(inset).verticalScroll(rememberScrollState()).padding(horizontal=if(wide && !compact) 32.dp else 16.dp,vertical=if(compact) 10.dp else 18.dp),verticalArrangement=Arrangement.spacedBy(if(compact) 12.dp else 20.dp)) {
                        val problem = if (!engine.available) "This device does not expose Samsung pointer customization. You can still preview and save designs." else engineError
                        if (problem != null && page in listOf(Screen.Home, Screen.Editor, Screen.Settings)) {
                            Surface(shape=panelShape,color=MaterialTheme.colorScheme.errorContainer) {
                                Text(problem,Modifier.fillMaxWidth().padding(16.dp),color=MaterialTheme.colorScheme.onErrorContainer)
                            }
                        }
                        when(page) {
                            Screen.Home -> {
                                Text("Your pointer",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.SemiBold)
                                Hero(draft,images,wide)
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                                    Button(onClick={apply()},enabled=engine.available&&!busy,modifier=Modifier.weight(1f).heightIn(min=56.dp)) { Text(if(busy) "Working…" else "Apply pointer") }
                                    OutlinedButton(onClick={screen=Screen.Editor.name},modifier=Modifier.weight(1f).heightIn(min=56.dp)) { Text("Customize") }
                                }
                                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) { Text("Explore the collection",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f)); TextButton(onClick={screen=Screen.Library.name}) { Text("View all") } }
                                Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) { Presets.featured.take(if(wide) 3 else 2).forEach { p -> PointerTile(p,images,p.id in state.favorites,{edit(p.design);screen=Screen.Editor.name},{scope.launch {store.change { it.copy(favorites=toggle(it.favorites,p.id)) }}},Modifier.weight(1f)) } }
                                TextButton(enabled=engine.available&&!busy,onClick={confirmRestore=true}) { Text("Restore system default") }
                            }
                            Screen.Library -> {
                                Text("Pointers",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.SemiBold)
                                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) { (listOf("All","Favorites","My designs") + Presets.collections.map { it.name }).forEach { f -> FilterChip(selected=filter==f,onClick={filter=f},label={Text(f)}) } }
                                OutlinedButton(onClick={importer.launch("image/*")},enabled=!busy,modifier=Modifier.fillMaxWidth().heightIn(min=52.dp)) { Text("Import image") }
                                val entries = when (filter) {
                                    "My designs" -> state.saved
                                    "Favorites" -> (Presets.all + state.saved).filter { it.id in state.favorites }
                                    else -> Presets.collections.firstOrNull { it.name == filter }?.pointers ?: (Presets.all + state.saved)
                                }
                                if(entries.isEmpty()) FeaturePanel("Nothing here yet","Make it personal","Save a design or favorite a pointer to see it here.")
                                entries.chunked(if(wide) 4 else 2).forEach { row -> Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                                    row.forEach { p -> PointerTile(p,images,p.id in state.favorites,{edit(p.design);screen=Screen.Editor.name},{scope.launch { store.change { it.copy(favorites=toggle(it.favorites,p.id)) } }},Modifier.weight(1f)) }
                                    repeat((if(wide)4 else 2)-row.size) { Spacer(Modifier.weight(1f)) }
                                } }
                                if(state.saved.isNotEmpty()) { Text("Manage saved designs",style=MaterialTheme.typography.titleMedium); state.saved.forEach { p -> Row(verticalAlignment=Alignment.CenterVertically) { Text(p.name,Modifier.weight(1f)); TextButton(onClick={scope.launch {store.change { it.copy(saved=it.saved.filterNot { item -> item.id==p.id },favorites=it.favorites-p.id) }}}) { Text("Remove") } } } }
                            }
                            Screen.Editor -> {
                                SectionTitle("POINTER STUDIO","Make it yours","Fine-tune the shape, color and precision.")
                                if(wide) Row(horizontalArrangement=Arrangement.spacedBy(24.dp)) { Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(16.dp)) { Hero(draft,images,false); Precision(draft,images,::edit) }; Column(Modifier.weight(1f)) { EditorControls(draft,::edit) } }
                                else { Hero(draft,images,false); EditorControls(draft,::edit); Precision(draft,images,::edit) }
                                Panel("Display scaling") {
                                    Text("Choose a display as the size reference. Samsung's native pointer request is system-wide.",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                        FilterChip(selected=target==null,onClick={scope.launch{store.change{it.copy(densityDisplay=null)}}},label={Text("Current screen")})
                                        displays.filter { it.id != currentDisplay?.displayId || it.id == target?.id }.forEach { display ->
                                            FilterChip(selected=target?.id==display.id,onClick={scope.launch{store.change{it.copy(densityDisplay=display.id)}}},label={Text(if(display.id==Display.DEFAULT_DISPLAY) "Tablet" else display.name)})
                                        }
                                    }
                                    Text("External size  ${(scale * 100).roundToInt()}%",style=MaterialTheme.typography.titleMedium)
                                    Slider(value=scale,onValueChange={scale=it},valueRange=.25f..2f,steps=34,
                                        onValueChangeFinished={val selected=scale;scope.launch{store.change{it.copy(externalScale=selected)}}},
                                        modifier=Modifier.semantics{contentDescription="External screen size factor"})
                                    TextButton(onClick={scale=1f;scope.launch{store.change{it.copy(externalScale=1f)}}}) { Text("Reset to 100%") }
                                    val pixels=PointerRenderer.pixelSize(draft,pointerDensity)
                                    Text("Next Apply: $pixels px · ${target?.name ?: currentDisplay?.name ?: "this screen"} · display density ${(density * 100).roundToInt()/100f} · ${if(external) "external" else "tablet"}",
                                        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text("If the DeX pointer is too large, try 50% and apply again. This can also change the tablet pointer.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) { Button(onClick={apply()},enabled=engine.available&&!busy,modifier=Modifier.weight(1f).heightIn(min=56.dp)) { Text("Apply") }; OutlinedButton(onClick={saveDialog=true},modifier=Modifier.weight(1f).heightIn(min=56.dp)) { Text("Save design") } }
                            }
                            Screen.Settings -> {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Settings", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "Customize Pointify’s look, choose whether to reapply your pointer at startup, and find app information.",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                AppearanceControls(state) { transform -> scope.launch { store.change(transform) } }
                                Panel("System & privacy") {
                                    ToggleRow("Remouse on boot","Reapply the last pointer and size after Android starts.",state.remouseOnBoot) { enabled ->
                                        scope.launch { store.change { it.copy(remouseOnBoot=enabled) } }
                                    }
                                    Text("Only a system pointer request is sent. No network, analytics, accessibility or mouse monitoring.")
                                    OutlinedButton(onClick={confirmRestore=true},enabled=engine.available&&!busy){Text("Restore default pointer")}
                                    TextButton(onClick={about=true}) {Text("About, compatibility & credits")}
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if(saveDialog) { var name by remember {mutableStateOf("")}; AlertDialog(onDismissRequest={saveDialog=false},title={Text("Save your design")},text={OutlinedTextField(value=name,onValueChange={name=it.take(40)},label={Text("Name")},singleLine=true,keyboardOptions=KeyboardOptions(capitalization=KeyboardCapitalization.Words))},confirmButton={TextButton(enabled=name.isNotBlank(),onClick={val p=SavedPointer(UUID.randomUUID().toString(),name.trim(),draft);scope.launch{store.change{it.copy(saved=it.saved+p)}};saveDialog=false}){Text("Save")}},dismissButton={TextButton(onClick={saveDialog=false}){Text("Cancel")}}) }
    if(confirmRestore) AlertDialog(onDismissRequest={confirmRestore=false},title={Text("Restore system pointer?")},text={Text("Your saved designs stay in the library.")},confirmButton={TextButton(onClick={confirmRestore=false;restore()}){Text("Restore")}},dismissButton={TextButton(onClick={confirmRestore=false}){Text("Cancel")}})
    if(about) AlertDialog(onDismissRequest={about=false},title={Text("Pointify")},text={Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){Text("Custom Mouse Pointers · 0.2.0-dev");Text("Experimental Samsung native customization for Android 15+. API availability is not a guarantee of firmware support. Other devices and root support are planned.");Text("Independent implementation informed by the CustomCursor and OpenMouse investigations. Launcher artwork from CustomCursor.");Text("Private by design: no internet permission, trackers, Accessibility service or background service. Imported images remain in the app's private storage.");Text("Developer: Eitan Alroy")}},confirmButton={TextButton(onClick={about=false}){Text("Done")}})
}
private fun toggle(set:Set<String>,id:String)=if(id in set)set-id else set+id

@Composable private fun BrandMark() {
    Image(painterResource(R.mipmap.ic_launcher), contentDescription=null, modifier=Modifier.size(36.dp))
}
@Composable private fun NavGlyph(s:Screen) { val c=LocalContentColor.current; Canvas(Modifier.size(24.dp)) { val w=size.width; val h=size.height; val stroke=Stroke(width=w*.085f,cap=StrokeCap.Round,join=StrokeJoin.Round)
    fun line(x1:Float,y1:Float,x2:Float,y2:Float)=drawLine(c,Offset(w*x1,h*y1),Offset(w*x2,h*y2),stroke.width,StrokeCap.Round)
    when(s){Screen.Home->{val p=Path().apply{moveTo(w*.12f,h*.46f);lineTo(w*.5f,h*.12f);lineTo(w*.88f,h*.46f);lineTo(w*.77f,h*.46f);lineTo(w*.77f,h*.88f);lineTo(w*.23f,h*.88f);lineTo(w*.23f,h*.46f);close()};drawPath(p,c,style=stroke)};Screen.Library->{for(i in 0..1)for(j in 0..1)drawRoundRect(c,Offset(w*(.12f+i*.46f),h*(.12f+j*.46f)),Size(w*.32f,h*.32f),androidx.compose.ui.geometry.CornerRadius(w*.06f),style=stroke)};Screen.Editor->{line(.15f,.24f,.85f,.24f);line(.15f,.5f,.85f,.5f);line(.15f,.76f,.85f,.76f);drawCircle(c,w*.10f,Offset(w*.34f,h*.24f));drawCircle(c,w*.10f,Offset(w*.68f,h*.5f));drawCircle(c,w*.10f,Offset(w*.45f,h*.76f))};Screen.Settings->{drawCircle(c,w*.33f,style=stroke);drawCircle(c,w*.12f,style=stroke);for(i in 0..7){val a=i*Math.PI/4;val x=kotlin.math.cos(a).toFloat();val y=kotlin.math.sin(a).toFloat();line(.5f+x*.34f,.5f+y*.34f,.5f+x*.45f,.5f+y*.45f)}} }
} }
@Composable private fun SectionTitle(eyebrow:String,title:String,body:String) { Column(verticalArrangement=Arrangement.spacedBy(6.dp)){Text(eyebrow,color=MaterialTheme.colorScheme.primary,fontSize=12.sp,fontWeight=FontWeight.Bold,letterSpacing=2.sp);Text(title,style=MaterialTheme.typography.displaySmall,fontWeight=FontWeight.SemiBold,letterSpacing=(-1).sp);Text(body,style=MaterialTheme.typography.bodyLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)} }
@Composable internal fun Panel(title:String,content:@Composable ColumnScope.()->Unit) { Card(shape=panelShape,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow),modifier=Modifier.fillMaxWidth()){Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){Text(title,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold);content()}} }
@Composable private fun FeaturePanel(title:String,subtitle:String,body:String) { Panel(title){Text(subtitle,color=MaterialTheme.colorScheme.primary,fontWeight=FontWeight.SemiBold);Text(body,color=MaterialTheme.colorScheme.onSurfaceVariant)} }
@Composable private fun Hero(d:PointerDesign,images:LocalImages,wide:Boolean) { Card(shape=panelShape,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow),modifier=Modifier.fillMaxWidth()) { Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) { Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){Text("Preview",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f))};Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){listOf(Color(0xfff3f4f6),Color(0xff202124)).forEachIndexed { i,bg -> Box(Modifier.weight(1f).height(if(wide) 232.dp else 170.dp).clip(RoundedCornerShape(20.dp)).background(bg),contentAlignment=Alignment.Center){Canvas(Modifier.matchParentSize()){val step=24.dp.toPx();var x=step/2;while(x<size.width){var y=step/2;while(y<size.height){drawCircle(if(i==0)Color(0xffe0e2e5) else Color(0xff333438),radius=.8.dp.toPx(),center=Offset(x,y));y+=step};x+=step}};PointerPreview(d,images,Modifier.size(if(wide)128.dp else 104.dp));Text(if(i==0)"LIGHT" else "DARK",Modifier.align(Alignment.BottomStart).padding(12.dp),color=if(i==0)Color(0xff546175) else Color(0xffc0c9da),fontSize=10.sp,letterSpacing=1.sp)}}};Text(if(d.imageId==null)"${d.shape.label} · ${d.sizeDp.roundToInt()} dp" else "Imported · ${d.sizeDp.roundToInt()} dp",Modifier.padding(horizontal=6.dp),style=MaterialTheme.typography.labelLarge)} } }
@Composable private fun PointerPreview(d:PointerDesign,images:LocalImages,modifier:Modifier) { val bmp by produceState<ImageBitmap?>(null,d,images){value=withContext(Dispatchers.Default){runCatching{PointerRenderer.render(d,3f,images.get(d.imageId)).bitmap.asImageBitmap()}.getOrNull()}};val preview=bmp;if(preview!=null)Image(preview,"Pointer preview",modifier) else Box(modifier,contentAlignment=Alignment.Center){Text("Image missing",style=MaterialTheme.typography.bodySmall)} }
@Composable private fun PointerTile(p:SavedPointer,images:LocalImages,fav:Boolean,onChoose:()->Unit,onFavorite:()->Unit,modifier:Modifier) { OutlinedCard(modifier=modifier,shape=RoundedCornerShape(22.dp),colors=CardDefaults.outlinedCardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)){Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){Box(Modifier.fillMaxWidth().height(108.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerLowest).clickable(onClick=onChoose).semantics{contentDescription="Choose ${p.name}"},contentAlignment=Alignment.Center){PointerPreview(p.design,images,Modifier.size(66.dp))};Row(verticalAlignment=Alignment.CenterVertically){Text(p.name,Modifier.weight(1f).clickable(onClick=onChoose),style=MaterialTheme.typography.titleSmall,maxLines=1);IconButton(onClick=onFavorite,modifier=Modifier.semantics{contentDescription=if(fav)"Remove ${p.name} from favorites" else "Favorite ${p.name}"}){Text(if(fav)"♥" else "♡",color=MaterialTheme.colorScheme.primary,fontSize=24.sp)}}}} }
@OptIn(ExperimentalLayoutApi::class)
@Composable private fun EditorControls(d:PointerDesign,onEdit:(PointerDesign)->Unit) { Column(verticalArrangement=Arrangement.spacedBy(16.dp)){Panel("Shape") {FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){PointerShape.entries.forEach { s -> FilterChip(selected=d.imageId==null&&d.shape==s,onClick={onEdit(d.withShape(s))},label={Text(s.label)})}}};if(d.imageId==null)Panel("Color & outline"){ColorPicker("Fill",d.fill){onEdit(d.copy(fill=it))};ColorPicker("Outline",d.outline){onEdit(d.copy(outline=it))};ValueSlider("Outline width",d.strokeDp,0f..4f," dp"){onEdit(d.copy(strokeDp=it))}};Panel("Size & visibility"){ValueSlider("Size",d.sizeDp,16f..64f," dp"){onEdit(d.copy(sizeDp=it))};ValueSlider("Opacity",d.opacity*100,10f..100f,"%"){onEdit(d.copy(opacity=it/100))}}} }
@Composable private fun ValueSlider(label:String,value:Float,range:ClosedFloatingPointRange<Float>,suffix:String,change:(Float)->Unit) { Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text(label,Modifier.weight(1f));Text(if(suffix==" dp"&&range.endInclusive==4f)"${(value*10).roundToInt()/10f}$suffix" else "${value.roundToInt()}$suffix",color=MaterialTheme.colorScheme.primary,fontWeight=FontWeight.Medium)};Slider(value=value,onValueChange=change,valueRange=range,modifier=Modifier.semantics{contentDescription=label}) }
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ColorPicker(label:String,value:Int,onChange:(Int)->Unit){val palette=listOf(0xff94caff,0xff4169e1,0xffc3a5ff,0xff86e1c2,0xffffcc80,0xffefb5d9,0xffffffff,0xff151515).map{it.toInt()};var custom by remember {mutableStateOf(false)};Text(label,style=MaterialTheme.typography.titleMedium);FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){palette.forEach{color -> val selected=color==value;Box(Modifier.size(48.dp).clip(CircleShape).border(if(selected)3.dp else 1.dp,if(selected)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,CircleShape).clickable{onChange(color)}.semantics{contentDescription="Color #${String.format("%06X",color and 0xffffff)}";this.selected=selected},contentAlignment=Alignment.Center){Box(Modifier.size(32.dp).clip(CircleShape).background(Color(color)))}};OutlinedButton(onClick={custom=true}){Text("Custom")}};if(custom){var hex by remember{mutableStateOf(String.format("%06X",value and 0xffffff))};val valid=hex.matches(Regex("[0-9a-fA-F]{6}"));AlertDialog(onDismissRequest={custom=false},title={Text("Custom $label color")},text={OutlinedTextField(value=hex,onValueChange={hex=it.removePrefix("#").take(6)},label={Text("RGB hex")},prefix={Text("#")},isError=!valid,singleLine=true)},confirmButton={TextButton(enabled=valid,onClick={onChange((0xff000000L or hex.toLong(16)).toInt());custom=false}){Text("Use color")}},dismissButton={TextButton(onClick={custom=false}){Text("Cancel")}})} }
@Composable private fun Precision(d:PointerDesign,images:LocalImages,onEdit:(PointerDesign)->Unit){Panel("Click point"){Text("Move the target to the exact click location.",color=MaterialTheme.colorScheme.onSurfaceVariant);Box(Modifier.size(150.dp).align(Alignment.CenterHorizontally).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceContainerLowest),contentAlignment=Alignment.Center){PointerPreview(d,images,Modifier.fillMaxSize());Canvas(Modifier.fillMaxSize()){val p=Offset(size.width*d.hotspotX,size.height*d.hotspotY);drawCircle(Color.White,7.dp.toPx(),p);drawCircle(Color(0xffd23b57),4.dp.toPx(),p)}};ValueSlider("Horizontal",d.hotspotX*100,0f..99f,"%"){onEdit(d.copy(hotspotX=it/100))};ValueSlider("Vertical",d.hotspotY*100,0f..99f,"%"){onEdit(d.copy(hotspotY=it/100))};TextButton(onClick={onEdit(d.resetHotspot())}){Text("Reset click point")}} }
@Composable internal fun ToggleRow(title:String,subtitle:String,checked:Boolean,onChange:(Boolean)->Unit){Row(verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f)){Text(title,fontWeight=FontWeight.Medium);Text(subtitle,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)};Switch(checked=checked,onCheckedChange=onChange)} }
