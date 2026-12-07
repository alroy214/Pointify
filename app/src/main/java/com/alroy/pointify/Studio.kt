package com.alroy.pointify

import android.os.Bundle
import android.os.Build
import android.content.Intent
import android.content.ClipData
import androidx.core.content.FileProvider
import java.io.File
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.abs
import kotlin.math.sin
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.constrainHeight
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
import androidx.compose.ui.platform.testTag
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

private data class DisplaySpec(val id:Int,val name:String,val density:Float)
internal val LocalAppearance = compositionLocalOf { Appearance() }
internal data class PersonalPalette(val colors:List<Int>,val add:(Int)->Unit,val remove:(Int)->Unit)
internal val LocalPersonalPalette = compositionLocalOf { PersonalPalette(emptyList(),{}, {}) }
internal val panelShape: RoundedCornerShape
    @Composable get() = RoundedCornerShape(if (LocalAppearance.current.roundedPanels) 28.dp else 0.dp)
private fun displaySpecs(context:android.content.Context,dm:DisplayManager):List<DisplaySpec> = dm.displays.mapNotNull { display ->
    runCatching { DisplaySpec(display.displayId,display.name,context.createDisplayContext(display).resources.displayMetrics.density) }.getOrNull()
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable internal fun Studio(state:StudioState, store:StudioStore, images:LocalImages, engine:PointerEngine) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var screen by rememberSaveable { mutableStateOf(Screen.Home.name) }
    val page=Screen.valueOf(screen)
    val homeScroll=rememberScrollState()
    var geometry by remember { mutableStateOf(StageGeometry()) }
    val editorScroll=rememberScrollState()
    val libraryScroll=rememberScrollState()
    val settingsScroll=rememberScrollState()
    var pendingDetail by rememberSaveable { mutableStateOf<String?>(null) }
    // The Home design is independent of the temporary editor selection.
    var homeDraft by remember { mutableStateOf(state.draft) }
    var homeProfileId by remember { mutableStateOf(state.activeProfileId) }
    var draft by remember { mutableStateOf(homeDraft) }
    var savedDraft by remember { mutableStateOf(homeDraft) }
    var activeProfileId by remember { mutableStateOf(homeProfileId) }
    var savingDesign by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var previewJob by remember { mutableStateOf<Job?>(null) }
    var previewSeconds by remember { mutableIntStateOf(0) }
    fun restoreEditorFromHome() {
        draft=homeDraft
        savedDraft=homeDraft
        activeProfileId=homeProfileId
    }
    fun finishEditor() {
        previewJob?.cancel()
        restoreEditorFromHome()
    }
    fun openDetail(section:Screen,anchor:String="top") {
        val previous=Screen.valueOf(screen)
        if(previous==Screen.Editor && section!=Screen.Editor) finishEditor()
        if(previous!=Screen.Editor && section==Screen.Editor) restoreEditorFromHome()
        pendingDetail=anchor
        screen=section.name
    }
    val dirty = draft != savedDraft
    var pendingExit by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingSection by rememberSaveable { mutableStateOf<String?>(null) }
    val scrollProgress by remember { derivedStateOf { geometry.progress(homeScroll.value) } }
    val visibleSection=Screen.entries[geometry.active(homeScroll.value)]
    val mainExtent=homeScroll.maxValue
    LaunchedEffect(page,pendingSection,geometry,mainExtent) {
        val targetSection=pendingSection
        if(page==Screen.Home && targetSection!=null && geometry.ready && mainExtent!=Int.MAX_VALUE) {
            // Wait for the scroll modifier to publish the same natural extent.
            if(mainExtent==geometry.maxScroll) {
                val offset=geometry.targets[Screen.valueOf(targetSection).ordinal]
                homeScroll.animateScrollTo(offset)
                pendingSection=null
            }
        }
    }
    fun requestExit(action:()->Unit) {
        if(savingDesign || (busy && previewJob==null)) return
        if(page==Screen.Editor) {
            previewJob?.cancel()
            val leave:()->Unit={ finishEditor(); action() }
            if(dirty) pendingExit=leave else leave()
        } else action()
    }
    fun backToMain() {
        requestExit { pendingSection=null; screen=Screen.Home.name }
    }
    BackHandler(enabled=page!=Screen.Home) { backToMain() }
    fun navigate(section:Screen) {
        if(page==Screen.Home) pendingSection=section.name
        else if(section!=page) requestExit { pendingSection=section.name; screen=Screen.Home.name }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) previewJob?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            previewJob?.cancel()
        }
    }
    var status by remember { mutableStateOf<String?>(null) }
    var engineError by remember { mutableStateOf<String?>(null) }
    var scale by remember { mutableFloatStateOf(state.externalScale) }
    var tabletScale by remember { mutableFloatStateOf(state.tabletScale) }
    var saveDialog by remember { mutableStateOf(false) }
    var removeDesignId by rememberSaveable { mutableStateOf<String?>(null) }
    var about by remember { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf(false) }
    var resetOptions by rememberSaveable { mutableStateOf(false) }
    var confirmSettingsReset by rememberSaveable { mutableStateOf(false) }
    var confirmFactoryReset by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("All") }
    var suggestedFilter by rememberSaveable { mutableStateOf("All styles") }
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
    val pointerDensity = PointerRenderer.profileDensity(density, external, tabletScale, scale)
    fun edit(d:PointerDesign) {
        if(savingDesign || busy) return
        draft=d.validated()
        if(page==Screen.Home) {
            val snapshot=draft
            homeDraft=snapshot
            savedDraft=snapshot
            val id=homeProfileId
            scope.launch { store.change { it.copy(draft=snapshot,savedDraft=snapshot,activeProfileId=id?.takeIf { candidate -> it.saved.any { p -> p.id==candidate } }) } }
        }
    }
    fun selectPointer(p:SavedPointer) {
        if(savingDesign || busy) return
        openDetail(Screen.Editor)
        val snapshot=p.design.validated()
        val id=p.id.takeIf { candidate -> state.saved.any { it.id==candidate } }
        draft=snapshot
        savedDraft=snapshot
        activeProfileId=id
    }
    fun persistDesign(id:String,name:String?) {
        if(savingDesign || busy) return
        val snapshot=draft
        savingDesign=true
        scope.launch {
            try {
                store.change { it.saveProfile(id,name,snapshot) }
                activeProfileId=id
                savedDraft=snapshot
                saveDialog=false
                status=if(name==null) "Design updated" else "Design saved"
            } catch(e:kotlinx.coroutines.CancellationException) { throw e }
            catch(e:Exception) { status="Could not save design. Please try again." }
            finally { savingDesign=false }
        }
    }
    fun saveCurrent() {
        if(savingDesign || busy) return
        val id=activeProfileId
        if(id==null) saveDialog=true else persistDesign(id,null)
    }
    fun resetProfiles() {
        scale=1f; tabletScale=1f
        scope.launch { store.change { it.copy(externalScale=1f,tabletScale=1f,densityDisplay=null) } }
    }
    fun resetDraft() { edit(StudioState().draft); resetProfiles() }
    fun resetSettings() {
        if(busy||savingDesign) return
        busy=true
        scope.launch {
            try {
                store.change { it.copy(remouseOnBoot=false,theme=ThemeMode.System,dynamic=false,appearance=Appearance()) }
                resetOptions=false; confirmSettingsReset=false; status="Settings reset"
            } catch(e:kotlinx.coroutines.CancellationException) { throw e }
            catch(e:Exception) { status="Could not reset settings" }
            finally { busy=false }
        }
    }
    fun factoryReset() {
        if(busy||savingDesign) return
        busy=true; savingDesign=true
        scope.launch {
            try {
                val result=PointerRequests.factoryReset(store,engine)
                val defaults=StudioState()
                homeDraft=defaults.draft; homeProfileId=null
                draft=defaults.draft; savedDraft=defaults.draft; activeProfileId=null
                scale=defaults.externalScale; tabletScale=defaults.tabletScale
                filter="All"; suggestedFilter="All styles"; removeDesignId=null; pendingExit=null
                val cleaned=withContext(Dispatchers.IO) {
                    val local=images.clearAll()
                    val shared=File(context.cacheDir,"shared-profiles").deleteRecursively()
                    local && shared
                }
                engineError=if(result is EngineResult.Failed && engine.available) "Could not restore the system pointer. ${result.reason}" else null
                status=when {
                    !cleaned -> "Pointify reset, but some local files could not be removed"
                    result is EngineResult.Failed && engine.available -> "Pointify reset; system pointer restore failed"
                    else -> "Pointify reset"
                }
                confirmFactoryReset=false; resetOptions=false
                pendingSection=Screen.Home.name; screen=Screen.Home.name
            } catch(e:kotlinx.coroutines.CancellationException) { throw e }
            catch(e:Exception) { status="Could not complete factory reset. Please try again." }
            finally { busy=false; savingDesign=false }
        }
    }
    fun apply() {
        if(busy || savingDesign || !engine.available) return
        val snapshot=if(page==Screen.Home) homeDraft else draft
        val profileId=if(page==Screen.Home) homeProfileId else activeProfileId
        busy=true
        android.util.Log.i("Pointify", "Apply: display=${target?.id ?: currentDisplay?.displayId} name=${target?.name ?: currentDisplay?.name} external=$external density=$density factor=${if(external) scale else tabletScale} bitmapPx=${PointerRenderer.pixelSize(snapshot,pointerDensity)} mode=${currentDisplay?.mode?.physicalWidth}x${currentDisplay?.mode?.physicalHeight}")
        scope.launch {
            try {
                when(val result=PointerRequests.apply(PointerRequest(snapshot,pointerDensity),store,images,engine,profileId)) {
                    EngineResult.Submitted -> {
                        homeDraft=snapshot
                        homeProfileId=profileId
                        if(Screen.valueOf(screen)!=Screen.Editor) restoreEditorFromHome()
                        engineError=null
                        status="Pointer request sent"
                    }
                    is EngineResult.Failed -> engineError="Could not apply the pointer. ${result.reason}"
                }
            } catch(e:kotlinx.coroutines.CancellationException) { throw e }
            catch(e:Exception) { engineError="Could not apply the pointer. ${e.message ?: e.javaClass.simpleName}" } finally { busy=false }
        }
    }
    fun previewPointer() {
        if (busy || savingDesign || !engine.available ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val request = PointerRequest(draft, pointerDensity)
        busy = true
        previewJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var rollbackFailed = false
            try {
                val result = PointerRequests.preview(
                    request, store, images, engine,
                    onTick = { previewSeconds = it },
                    onRollback = { rollback ->
                        rollbackFailed = rollback is EngineResult.Failed
                        if (rollback is EngineResult.Failed) {
                            engineError = "Could not restore the previous pointer. ${rollback.reason}"
                            status = "Preview ended, but restoring the pointer failed."
                        }
                    }
                )
                if (!rollbackFailed) {
                    when (result) {
                        EngineResult.Submitted -> engineError = null
                        is EngineResult.Failed -> engineError = "Could not preview the pointer. ${result.reason}"
                    }
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!rollbackFailed) engineError = "Could not preview the pointer. ${error.message ?: error.javaClass.simpleName}"
            } finally {
                previewSeconds = 0
                busy = false
                previewJob = null
            }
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
        busy=true; scope.launch { try { val id=withContext(Dispatchers.IO) { images.import(uri) }; openDetail(Screen.Editor); activeProfileId=null; draft=draft.copy(imageId=id,hotspotX=.5f,hotspotY=.5f).validated(); status="Image imported. Adjust the click point before applying." } catch(e:Exception) { status=e.message ?: "Unable to import image" } finally { busy=false } }
    } }
    var exportProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    val exportLauncher=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val profile=state.saved.firstOrNull { it.id==exportProfileId }; exportProfileId=null
        if(uri!=null && profile!=null) {
            busy=true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val bytes=ProfileFiles.encode(profile,images)
                        context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("File unavailable")
                    }
                    status="Design exported"
                } catch(e:kotlinx.coroutines.CancellationException) { throw e }
                catch(e:Exception) { status="Could not export design" }
                finally { busy=false }
            }
        }
    }
    val profileImporter=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null && !busy && !savingDesign) {
            busy=true
            scope.launch {
                var imported:SavedPointer?=null
                try {
                    val profile=withContext(Dispatchers.IO) { ProfileFiles.read(context,uri,images) }
                    imported=profile
                    store.change { current ->
                        val names=current.saved.map { it.name }.toSet()
                        val name=if(profile.name !in names) profile.name else generateSequence(2) { it+1 }
                            .map { n -> val suffix=" ($n)"; profile.name.take(40-suffix.length)+suffix }
                            .first { it !in names }
                        current.copy(saved=current.saved+profile.copy(name=name))
                    }
                    imported=null
                    status="Design imported"
                    filter="My designs"; openDetail(Screen.Library)
                } catch(e:kotlinx.coroutines.CancellationException) { throw e }
                catch(e:Exception) { status="Could not import design: ${e.message ?: "Invalid file"}" }
                finally {
                    imported?.design?.imageId?.let { id -> images.remove(id) }
                    busy=false
                }
            }
        }
    }
    fun shareProfile(profile:SavedPointer) {
        if(busy || savingDesign) return
        busy=true
        scope.launch {
            try {
                val uri=withContext(Dispatchers.IO) {
                    val folder=File(context.cacheDir,"shared-profiles").apply { mkdirs() }
                    folder.listFiles()?.filter { System.currentTimeMillis()-it.lastModified()>86_400_000L }?.forEach { it.deleteRecursively() }
                    val unique=File(folder,UUID.randomUUID().toString()).apply { mkdirs() }
                    val file=File(unique,ProfileFiles.filename(profile)).apply { writeBytes(ProfileFiles.encode(profile,images)) }
                    FileProvider.getUriForFile(context,"${context.packageName}.profiles",file)
                }
                val send=Intent(Intent.ACTION_SEND).apply {
                    type="application/octet-stream"
                    putExtra(Intent.EXTRA_STREAM,uri)
                    clipData=ClipData.newRawUri(profile.name,uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(send,"Share design"))
            } catch(e:kotlinx.coroutines.CancellationException) { throw e }
            catch(e:Exception) { status="Could not share design" }
            finally { busy=false }
        }
    }
    val designActions=DesignActions(state.saved.map { it.id }.toSet(),!busy&&!savingDesign,
        export={ p -> exportProfileId=p.id; exportLauncher.launch(ProfileFiles.filename(p)) },
        share=::shareProfile, remove={ p -> removeDesignId=p.id })
    val snack=remember { SnackbarHostState() }
    LaunchedEffect(status) { status?.let { snack.showSnackbar(it); status=null } }
    val nav:@Composable (Boolean)->Unit = { rail ->
        val progress=if(page==Screen.Home) scrollProgress else page.ordinal.toFloat()
        val selected=if(page==Screen.Home) visibleSection else page
        val expand:(Screen)->Unit={ if(it==Screen.Home) navigate(it) else if(it!=page) requestExit { openDetail(it) } }
        if(rail) StudioRail(progress,selected,select={navigate(it)},expand=expand)
        else StudioBottomBar(progress,selected,select={navigate(it)},expand=expand)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide=maxWidth>=720.dp
        val rail = wide && !state.appearance.bottomNavigation
        val compact = state.appearance.compact
        Row(Modifier.fillMaxSize()) {
            if(rail) nav(true)
            Scaffold(modifier=Modifier.weight(1f),snackbarHost={
                if (previewSeconds > 0) {
                    Snackbar(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text("Temporary pointer preview. The previous Pointify pointer or system default will be restored.")
                    }
                } else SnackbarHost(snack)
            },topBar={ CenterAlignedTopAppBar(title={ Text(if(page==Screen.Home) "Pointify" else page.title,fontWeight=FontWeight.SemiBold) },navigationIcon={if(page!=Screen.Home) IconButton(onClick={backToMain()},modifier=Modifier.testTag("studio-back").semantics{contentDescription="Back"}) {
                    val color=LocalContentColor.current
                    Canvas(Modifier.size(24.dp)) {
                        val p=Path().apply { moveTo(size.width*.62f,size.height*.2f);lineTo(size.width*.3f,size.height*.5f);lineTo(size.width*.62f,size.height*.8f) }
                        drawPath(p,color,style=Stroke(width=2.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round))
                        drawLine(color,Offset(size.width*.3f,size.height*.5f),Offset(size.width*.83f,size.height*.5f),2.dp.toPx(),StrokeCap.Round)
                    }
                }},
                ) },bottomBar={if(!rail) nav(false)}) { inset ->
                if(page==Screen.Home) {
                    BoxWithConstraints(Modifier.fillMaxSize().padding(inset)) {
                    val viewport=constraints.maxHeight
                    val horizontal=if(wide && !compact) 32.dp else 16.dp
                    val vertical=if(compact) 10.dp else 18.dp
                    StudioStageLayout(viewport,homeScroll,horizontal,vertical,if(compact) 12.dp else 20.dp,{ if(geometry!=it) geometry=it }) {
                            Column(modifier=Modifier.fillMaxWidth().testTag("stage-Home"),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                        val problem = if (!engine.available) "This device does not expose Samsung pointer customization. You can still preview and save designs." else engineError
                        if (problem != null) {
                            Surface(shape=panelShape,color=MaterialTheme.colorScheme.errorContainer) {
                                Text(problem,Modifier.fillMaxWidth().padding(16.dp),color=MaterialTheme.colorScheme.onErrorContainer)
                            }
                        }
                                Text("Your studio",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.SemiBold)
                                Hero(homeDraft,images,wide,labelTag="home-preview-label")
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                                    Button(onClick={apply()},enabled=engine.available&&!busy,modifier=Modifier.weight(1f).heightIn(min=52.dp)) { ActionGlyph("apply"); Spacer(Modifier.width(8.dp)); Text(if(busy) "Working…" else "Apply pointer") }
                                    OutlinedButton(onClick={openDetail(Screen.Editor)},modifier=Modifier.weight(1f).heightIn(min=52.dp)) { Text("Customize") }
                                }
                            }
                            Column(modifier=Modifier.fillMaxWidth().testTag("stage-Library"),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                                val favorites=(Presets.all+state.saved).filter { it.id in state.favorites }
                                val columns=if(wide) 4 else 2
                                StudioSection("Pointers","Your collection", {filter="All";openDetail(Screen.Library)}) {
                                    SectionLink("Favorites", "${favorites.size} saved", {filter="Favorites";openDetail(Screen.Library)})
                                    if(favorites.isNotEmpty()) PointerGrid(favorites.take(columns),columns,images,state.favorites,
                                        {selectPointer(it)},
                                        {p->scope.launch{store.change{it.copy(favorites=toggle(it.favorites,p.id))}}},actions=designActions)
                                    MiniDivider()
                                    SectionLink("My designs", "${state.saved.size} designs", {filter="My designs";openDetail(Screen.Library)})
                                    if(state.saved.isNotEmpty()) PointerGrid(state.saved.take(columns),columns,images,state.favorites,
                                        {selectPointer(it)},
                                        {p->scope.launch{store.change{it.copy(favorites=toggle(it.favorites,p.id))}}},actions=designActions)
                                    DesignImportActions(!busy&&!savingDesign,{importer.launch("image/*")},{profileImporter.launch(arrayOf("*/*"))})
                                    MiniDivider()
                                    SectionLink("Suggested", "Explore collections", {filter="Suggested";suggestedFilter="All styles";openDetail(Screen.Library)})
                                    PointerGrid(Presets.featured.take(columns),columns,images,state.favorites,
                                        {selectPointer(it)},
                                        {p->scope.launch{store.change{it.copy(favorites=toggle(it.favorites,p.id))}}})
                                }
                            }
                            Column(modifier=Modifier.fillMaxWidth().testTag("stage-Editor"),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                                StudioSection("Customize","Make the pointer yours",{openDetail(Screen.Editor)}) {
                                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                        Text("Quick adjustments",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
                                        ResetButton("Quick adjustments") {
                                            val defaults=StudioState().draft
                                            edit(draft.copy(sizeDp=defaults.sizeDp,opacity=defaults.opacity))
                                        }
                                    }
                                    ValueSlider("Size",draft.sizeDp,16f..64f," dp"){edit(draft.copy(sizeDp=it))}
                                    ValueSlider("Transparency",(1f-draft.opacity)*100,0f..90f,"%"){edit(draft.copy(opacity=1f-it/100))}
                                    MiniDivider()
                                    SectionLink("Shape & colors", if(draft.imageId==null) draft.shape.label else "Imported image", {openDetail(Screen.Editor,"shape")})
                                    MiniDivider()
                                    SectionLink("Display scaling", "Tablet ${(tabletScale*100).roundToInt()}% · External ${(scale*100).roundToInt()}%", {openDetail(Screen.Editor,"scaling")})
                                    MiniDivider()
                                    SectionLink("Click point", "Adjust precision", {openDetail(Screen.Editor,"precision")})
                                }
                            }
                            Column(modifier=Modifier.fillMaxWidth().testTag("studio-main-end"),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                                StudioSection("Settings","Pointer behavior and app preferences",{openDetail(Screen.Settings)}) {
                                    ToggleRow("Remouse on boot","Reapply the last pointer after restart.",state.remouseOnBoot){ enabled ->
                                        scope.launch{store.change{it.copy(remouseOnBoot=enabled)}}
                                    }
                                    MiniDivider()
                                    SectionLink("App appearance", if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && state.dynamic) "Wallpaper colors" else state.theme.name, {openDetail(Screen.Settings,"appearance")})
                                    MiniDivider()
                                    SectionLink("About","Privacy and app details",{openDetail(Screen.Settings,"about")})
                                    MiniDivider()
                                    SectionLink("Reset","Settings and factory reset",{if(!busy&&!savingDesign) resetOptions=true},icon="reset")
                                }
                            }
                    }
                    }
                } else key(page) {
                    val detailScroll=when(page){Screen.Editor->editorScroll;Screen.Library->libraryScroll;else->settingsScroll}
                    var viewportCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
                    val anchors=remember { mutableStateMapOf<String,LayoutCoordinates>() }
                    fun anchor(name:String)=Modifier.testTag("detail-"+name).onGloballyPositioned { anchors[name]=it }
                    val requested=pendingDetail
                    val destination=requested?.let { anchors[it] }
                    val viewport=viewportCoordinates
                    LaunchedEffect(requested,destination,viewport,detailScroll.maxValue) {
                        if(requested=="top") {
                            detailScroll.scrollTo(0)
                            pendingDetail=null
                        } else if(requested!=null && destination?.isAttached==true && viewport?.isAttached==true && detailScroll.maxValue!=Int.MAX_VALUE) {
                            val offset=viewport.localPositionOf(destination,Offset.Zero).y.roundToInt()+detailScroll.value
                            detailScroll.scrollTo(offset.coerceIn(0,detailScroll.maxValue))
                            pendingDetail=null
                        }
                    }
                    Box(Modifier.fillMaxSize().padding(inset).onGloballyPositioned { viewportCoordinates=it }) {
                    Column(Modifier.fillMaxSize().testTag("studio-detail-scroll").verticalScroll(detailScroll).padding(horizontal=if(wide && !compact) 32.dp else 16.dp,vertical=if(compact) 10.dp else 18.dp),verticalArrangement=Arrangement.spacedBy(if(compact) 12.dp else 20.dp)) {
                        val problem = if (!engine.available) "This device does not expose Samsung pointer customization. You can still preview and save designs." else engineError
                        if (problem != null && page in listOf(Screen.Home, Screen.Editor, Screen.Settings)) {
                            Surface(shape=panelShape,color=MaterialTheme.colorScheme.errorContainer) {
                                Text(problem,Modifier.fillMaxWidth().padding(16.dp),color=MaterialTheme.colorScheme.onErrorContainer)
                            }
                        }
                        when(page) {
                            Screen.Home -> Unit
                            Screen.Library -> {
                                Text("Pointers",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.SemiBold)
                                val tabs=listOf("All","Favorites","My designs","Suggested")
                                ScrollableTabRow(selectedTabIndex=tabs.indexOf(filter).coerceAtLeast(0),edgePadding=0.dp) {
                                    tabs.forEach { tab -> Tab(selected=filter==tab,onClick={filter=tab},text={Text(tab,maxLines=1)}) }
                                }
                                if(filter=="Suggested") {
                                    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                        (listOf("All styles")+Presets.collections.map{it.name}).forEach{ style ->
                                            FilterChip(selected=suggestedFilter==style,onClick={suggestedFilter=style},label={Text(style)})
                                        }
                                    }
                                }
                                if(filter=="All" || filter=="My designs") DesignImportActions(!busy&&!savingDesign,{importer.launch("image/*")},{profileImporter.launch(arrayOf("*/*"))})
                                val columns=if(wide) 4 else 2
                                val entries=when(filter) {
                                    "My designs" -> state.saved
                                    "Favorites" -> (Presets.all+state.saved).filter{it.id in state.favorites}
                                    "Suggested" -> Presets.collections.firstOrNull{it.name==suggestedFilter}?.pointers ?: Presets.all
                                    else -> Presets.all+state.saved
                                }
                                if(entries.isEmpty()) Column(Modifier.fillMaxWidth().testTag("studio-detail-end")) {
                                    FeaturePanel("Nothing here yet",if(filter=="Favorites") "Find a favorite" else "Make it personal",if(filter=="Favorites") "Tap the heart on any pointer to save it here." else "Save a pointer from Customize or import a design.")
                                }
                                if(filter=="All") {
                                    if(state.saved.isNotEmpty()) {
                                        Text("My designs",style=MaterialTheme.typography.titleLarge)
                                        PointerGrid(state.saved,columns,images,state.favorites,{selectPointer(it)},{p->scope.launch{store.change{it.copy(favorites=toggle(it.favorites,p.id))}}},actions=designActions)
                                    }
                                    Text("Suggested",style=MaterialTheme.typography.titleLarge)
                                    PointerGrid(Presets.all,columns,images,state.favorites,{selectPointer(it)},{p->scope.launch{store.change{it.copy(favorites=toggle(it.favorites,p.id))}}},markEnd=true)
                                } else if(filter=="Suggested" && suggestedFilter=="All styles") {
                                    Presets.collections.forEach { collection ->
                                        Text(collection.name,style=MaterialTheme.typography.titleLarge)
                                        PointerGrid(collection.pointers,columns,images,state.favorites,{selectPointer(it)},{p->scope.launch{store.change{it.copy(favorites=toggle(it.favorites,p.id))}}},markEnd=collection==Presets.collections.last())
                                    }
                                } else PointerGrid(entries,columns,images,state.favorites,{selectPointer(it)},{p->scope.launch{store.change{it.copy(favorites=toggle(it.favorites,p.id))}}},markEnd=true,actions=designActions)
                            }
                            Screen.Editor -> {
                                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                    Box(Modifier.weight(1f)) { SectionTitle("POINTER STUDIO","Make it yours","Fine-tune the shape, color and precision.") }
                                    ResetButton("Design",::resetDraft)
                                }
                                Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                    DesignSaveActions(activeProfileId!=null,!busy&&!savingDesign,::saveCurrent,{saveDialog=true},engine.available&&!busy&&!savingDesign,::apply)
                                    EditorFileActions(state.saved.firstOrNull { it.id==activeProfileId },designActions,engine.available&&!busy&&!savingDesign,::previewPointer,previewSeconds,{previewJob?.cancel()},
                                        {importer.launch("image/*")},{profileImporter.launch(arrayOf("*/*"))})
                                }
                                if(wide) Row(horizontalArrangement=Arrangement.spacedBy(24.dp)) { Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(16.dp)) { Hero(draft,images,false); Precision(draft,images,::edit,anchor("precision")) }; Column(Modifier.weight(1f)) { EditorControls(draft,::edit,anchor("shape")) } }
                                else { Hero(draft,images,false); EditorControls(draft,::edit,anchor("shape")); Precision(draft,images,::edit,anchor("precision")) }
                                Column(Modifier.fillMaxWidth().testTag("studio-detail-end")) {
                                Panel("Display scaling",reset=::resetProfiles,modifier=anchor("scaling")) {
                                    Text("Size profiles",style=MaterialTheme.typography.titleMedium)
                                    Text("Save a different size for each display type. Choose the reference below before applying; Samsung currently accepts only one global cursor bitmap.",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                        FilterChip(selected=target==null,onClick={scope.launch{store.change{it.copy(densityDisplay=null)}}},label={Text("Current screen")})
                                        displays.filter { it.id != currentDisplay?.displayId || it.id == target?.id }.forEach { display ->
                                            FilterChip(selected=target?.id==display.id,onClick={scope.launch{store.change{it.copy(densityDisplay=display.id)}}},label={Text(if(display.id==Display.DEFAULT_DISPLAY) "Tablet" else display.name)})
                                        }
                                    }
                                    Text("Tablet size  ${(tabletScale * 100).roundToInt()}%",style=MaterialTheme.typography.titleMedium)
                                    Slider(value=tabletScale,onValueChange={tabletScale=it},valueRange=.25f..2f,steps=34,
                                        onValueChangeFinished={val selected=tabletScale;scope.launch{store.change{it.copy(tabletScale=selected)}}},
                                        modifier=Modifier.semantics{contentDescription="Tablet pointer size factor"})
                                    Text("External size  ${(scale * 100).roundToInt()}%",style=MaterialTheme.typography.titleMedium)
                                    Slider(value=scale,onValueChange={scale=it},valueRange=.25f..2f,steps=34,
                                        onValueChangeFinished={val selected=scale;scope.launch{store.change{it.copy(externalScale=selected)}}},
                                        modifier=Modifier.semantics{contentDescription="External screen size factor"})
                                    val pixels=PointerRenderer.pixelSize(draft,pointerDensity)
                                    Text("Next Apply: $pixels px · ${target?.name ?: currentDisplay?.name ?: "this screen"} · display density ${(density * 100).roundToInt()/100f} · ${if(external) "external" else "tablet"}",
                                        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text("Separate profiles are stored, but Samsung applies one global cursor. Independent live scaling is unavailable with this engine.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                    TextButton(onClick={
                                        val report=buildString {
                                            appendLine("Pointify display diagnostics")
                                            appendLine("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}; API ${android.os.Build.VERSION.SDK_INT}")
                                            displays.forEach { display ->
                                                appendLine("Display ${display.id}: density=${display.density}; name=${display.name}")
                                            }
                                            appendLine("Tablet scale=$tabletScale; external scale=$scale")
                                            appendLine("Current display=${currentDisplay?.displayId}; selected reference=${target?.id}")
                                            appendLine("Requested bitmap=${PointerRenderer.pixelSize(draft,pointerDensity)} px")
                                            if(engine is SamsungEngine) appendLine(engine.describePointerApis())
                                        }
                                        context.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(
                                            android.content.ClipData.newPlainText("Pointify diagnostics",report))
                                        status="Display diagnostics copied"
                                    }) { Text("Copy display diagnostics") }

                                }
                                }
                            }
                            Screen.Settings -> {
                                Text("Settings",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.SemiBold)
                                Panel("Pointer behavior",reset={scope.launch { store.change { it.copy(remouseOnBoot=false) } }}) {
                                    ToggleRow("Remouse on boot","Reapply the last pointer after restart.",state.remouseOnBoot) { enabled ->
                                        scope.launch{store.change{it.copy(remouseOnBoot=enabled)}}
                                    }
                                    MiniDivider()
                                    OutlinedButton(onClick={confirmRestore=true},enabled=engine.available&&!busy,modifier=Modifier.fillMaxWidth()){ActionGlyph("reset"); Spacer(Modifier.width(8.dp)); Text("Restore system pointer")}
                                }
                                Text("App appearance",modifier=anchor("appearance"),style=MaterialTheme.typography.titleLarge)
                                AppearanceControls(state) { transform -> scope.launch { store.change(transform) } }
                                Panel("About",modifier=anchor("about")) {
                                    SectionLink("Compatibility & credits","Version, supported devices and developer",{about=true})
                                    MiniDivider()
                                    Text("Privacy",style=MaterialTheme.typography.titleMedium)
                                    Text("On-device only. No internet access, analytics, mouse monitoring or accessibility service.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Column(Modifier.fillMaxWidth().testTag("studio-detail-end")) {
                                    Panel("Reset") {
                                        SectionLink("Reset settings","Restore preferences and appearance; keep designs.",{if(!busy&&!savingDesign) confirmSettingsReset=true})
                                        MiniDivider()
                                        SectionLink("Factory reset","Delete Pointify data and restore defaults.",{if(!busy&&!savingDesign) confirmFactoryReset=true})
                                    }
                                }
                            }
                        }
                    }
                    }
                }
            }
        }
    }
    pendingExit?.let { exit ->
        AlertDialog(onDismissRequest={pendingExit=null},
            title={Text("Leave ${page.title}?")},
            text={Text("Unsaved editor changes will be discarded. Save a design to keep it in your library, or Apply to change the Home pointer.")},
            confirmButton={TextButton(onClick={pendingExit=null;exit()}){Text("Leave")}},
            dismissButton={TextButton(onClick={pendingExit=null}){Text("Stay here")}})
    }
    state.saved.firstOrNull { it.id==removeDesignId }?.let { p ->
        AlertDialog(onDismissRequest={removeDesignId=null},title={Text("Remove design?")},
            text={Text("Remove \"${p.name}\" from My designs?")},
            confirmButton={TextButton(enabled=!busy&&!savingDesign,onClick={
                removeDesignId=null
                savingDesign=true
                scope.launch {
                    try {
                        store.change { it.copy(saved=it.saved.filterNot { item->item.id==p.id },
                            favorites=it.favorites-p.id,activeProfileId=it.activeProfileId.takeUnless { id->id==p.id }) }
                        if(activeProfileId==p.id) activeProfileId=null
                        if(homeProfileId==p.id) homeProfileId=null
                        status="Design removed"
                    } catch(e:kotlinx.coroutines.CancellationException) { throw e }
                    catch(e:Exception) { status="Could not remove design" }
                    finally { savingDesign=false }
                }
            }){Text("Remove")}},dismissButton={TextButton(onClick={removeDesignId=null}){Text("Cancel")}})
    }
    if(saveDialog) {
        var name by rememberSaveable {mutableStateOf("")}
        val suggestedName=nextMouseDesignName(state.saved.map { it.name })
        AlertDialog(onDismissRequest={if(!savingDesign) saveDialog=false},
            title={Text("Save your design")},
            text={Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text("Design name",style=MaterialTheme.typography.labelMedium)
                OutlinedTextField(value=name,onValueChange={name=it.take(40)},enabled=!savingDesign,
                    modifier=Modifier.fillMaxWidth().testTag("design-name"),placeholder={Text(suggestedName)},
                    singleLine=true,keyboardOptions=KeyboardOptions(capitalization=KeyboardCapitalization.Words))
            }},
            confirmButton={TextButton(enabled=!savingDesign,onClick={
                persistDesign(UUID.randomUUID().toString(),name.trim().ifBlank { suggestedName })
            }){Text("Save")}},
            dismissButton={TextButton(enabled=!savingDesign,onClick={saveDialog=false}){Text("Cancel")}})
    }
    if(resetOptions) AlertDialog(
        onDismissRequest={if(!busy) resetOptions=false},
        title={Text("Reset options")},
        text={Column {
            SectionLink("Reset settings","Restore preferences and appearance. Keep your designs.",{
                if(!busy&&!savingDesign) { resetOptions=false; confirmSettingsReset=true }
            })
            MiniDivider()
            SectionLink("Factory reset","Delete Pointify data and restore its defaults.",{
                if(!busy) { resetOptions=false; confirmFactoryReset=true }
            })
        }},
        confirmButton={TextButton(enabled=!busy,onClick={resetOptions=false}){Text("Cancel")}})
    if(confirmSettingsReset) AlertDialog(
        onDismissRequest={if(!busy) confirmSettingsReset=false},
        title={Text("Reset settings?")},
        text={Text("Restore Pointify's preferences and appearance to their defaults. Your saved designs, favorites and current pointer design will be kept.")},
        confirmButton={TextButton(enabled=!busy&&!savingDesign,onClick={resetSettings()}){Text("Reset settings")}},
        dismissButton={TextButton(enabled=!busy,onClick={confirmSettingsReset=false}){Text("Cancel")}})
    if(confirmFactoryReset) AlertDialog(
        onDismissRequest={if(!busy) confirmFactoryReset=false},
        icon={CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.error){ActionGlyph("shield-alert")}},
        title={Text("Confirm factory reset?")},
        text={Text("This permanently deletes Pointify's saved designs, imported images, favorites, custom colors and preferences. It does not reset your device. Exported files outside Pointify are not deleted.")},
        confirmButton={TextButton(enabled=!busy,onClick={factoryReset()},colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.error)){Text("Factory reset")}},
        dismissButton={TextButton(enabled=!busy,onClick={confirmFactoryReset=false}){Text("Cancel")}})
    if(confirmRestore) AlertDialog(onDismissRequest={confirmRestore=false},title={Text("Restore system pointer?")},text={Text("Your saved designs stay in the library.")},confirmButton={TextButton(onClick={confirmRestore=false;restore()}){Text("Restore")}},dismissButton={TextButton(onClick={confirmRestore=false}){Text("Cancel")}})
    if(about) AlertDialog(onDismissRequest={about=false},title={Text("Pointify")},text={Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){Text("Custom Mouse Pointers · "+(context.packageManager.getPackageInfo(context.packageName,0).versionName ?: "Unknown"));Text("Android 10+ app compatibility. Native pointer customization requires a compatible Samsung firmware; API availability is not a guarantee of support. Other devices and root support are planned.");Text("Independent implementation informed by the CustomCursor and OpenMouse investigations. Launcher artwork from CustomCursor.");Text("Private by design: no internet permission, trackers, Accessibility service or background service. Imported images remain in the app's private storage.");Text("Developer: Eitan Alroy")}},confirmButton={TextButton(onClick={about=false}){Text("Done")}})
}
private fun toggle(set:Set<String>,id:String)=if(id in set)set-id else set+id

internal fun nextMouseDesignName(names:List<String>):String {
    val used=names.map { it.trim().lowercase(java.util.Locale.ROOT) }.toSet()
    return generateSequence(1) { it+1 }.map { "Mouse Design $it" }
        .first { it.lowercase(java.util.Locale.ROOT) !in used }
}

