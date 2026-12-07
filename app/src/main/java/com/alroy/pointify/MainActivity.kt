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
            val wallpaperActive = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && state?.dynamic == true
            val scheme = if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && state?.dynamic == true) {
                if(dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
            } else if(dark) darkColorScheme(primary=Color(0xffc8bfff),onPrimary=Color(0xff2d2158),primaryContainer=Color(0xff49377d),onPrimaryContainer=Color(0xffe8deff),secondary=Color(0xff9ee6d7),onSecondary=Color(0xff123b36),secondaryContainer=Color(0xff25534b),onSecondaryContainer=Color(0xffc3f3e9),background=Color(0xff16141c),surface=Color(0xff16141c),onSurface=Color(0xffe3e2e7),onBackground=Color(0xffe3e2e7),surfaceContainerLowest=Color(0xff100e15),surfaceContainerLow=Color(0xff211e2a),surfaceContainer=Color(0xff272332),surfaceContainerHigh=Color(0xff312c3c),surfaceContainerHighest=Color(0xff3d364a),surfaceTint=Color(0xffc8bfff))
            else lightColorScheme(primary=Color(0xff6446b5),onPrimary=Color.White,primaryContainer=Color(0xffe8deff),onPrimaryContainer=Color(0xff291650),secondary=Color(0xff196b60),onSecondary=Color.White,secondaryContainer=Color(0xffc3f3e9),onSecondaryContainer=Color(0xff073b35),background=Color(0xfffaf7ff),surface=Color(0xfffaf7ff),onSurface=Color(0xff211b2b),onBackground=Color(0xff211b2b),surfaceContainerLowest=Color.White,surfaceContainerLow=Color(0xfff2ecfa),surfaceContainer=Color(0xffeae2f5),surfaceContainerHigh=Color(0xffe1d7ee),surfaceContainerHighest=Color(0xffd9cce8),surfaceTint=Color(0xff6446b5))
            val appearance = state?.appearance ?: Appearance()
            val density = LocalDensity.current
            val colorScope = rememberCoroutineScope()
            val palette = PersonalPalette(state?.customColors.orEmpty(), add={ color ->
                colorScope.launch { store.change { current ->
                    current.copy(customColors=(listOf(color)+current.customColors).distinct().take(24))
                } }
            }, remove={ color ->
                colorScope.launch { store.change { current ->
                    current.copy(customColors=current.customColors.filterNot { it==color })
                } }
            })
            CompositionLocalProvider(
                LocalDensity provides Density(density.density * appearance.uiScale, density.fontScale * appearance.textScale),
                androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr,
                LocalAppearance provides appearance,
                LocalPersonalPalette provides palette
            ) {
                MaterialTheme(colorScheme = customizedColors(scheme, appearance, wallpaperColors = wallpaperActive)) {
                    Surface(Modifier.fillMaxSize()) { state?.let { Studio(it,store,images,engine) } ?: Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) { CircularProgressIndicator() } }
                }
            }
        }
    }
}

private enum class Screen(val title:String) { Home("Home"), Library("Pointers"), Editor("Customize"), Settings("Settings") }
private data class DisplaySpec(val id:Int,val name:String,val density:Float)
private val LocalAppearance = compositionLocalOf { Appearance() }
private data class PersonalPalette(val colors:List<Int>,val add:(Int)->Unit,val remove:(Int)->Unit)
private val LocalPersonalPalette = compositionLocalOf { PersonalPalette(emptyList(),{}, {}) }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun DesignSaveActions(hasSavedDesign:Boolean,enabled:Boolean,save:()->Unit,saveNew:()->Unit,canApply:Boolean,apply:()->Unit) {
    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
        FilledTonalButton(onClick=apply,enabled=canApply,modifier=Modifier.testTag("apply-design")) {
            ActionGlyph("apply"); Spacer(Modifier.width(8.dp)); Text("Apply")
        }
        if(hasSavedDesign) Button(onClick=save,enabled=enabled,modifier=Modifier.testTag("save-design")) {
            DesignSaveIcon(false); Spacer(Modifier.width(8.dp)); Text("Save")
        }
        if(hasSavedDesign) OutlinedButton(onClick=saveNew,enabled=enabled,modifier=Modifier.testTag("save-new-design")) {
            DesignSaveIcon(true); Spacer(Modifier.width(8.dp)); Text("Save as new")
        } else Button(onClick=saveNew,enabled=enabled,modifier=Modifier.testTag("save-new-design")) {
            DesignSaveIcon(true); Spacer(Modifier.width(8.dp)); Text("Save as new")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun EditorFileActions(profile:SavedPointer?,actions:DesignActions,canPreview:Boolean,preview:()->Unit,previewSeconds:Int,cancelPreview:()->Unit,importImage:()->Unit,importDesign:()->Unit) {
    var importMenu by remember { mutableStateOf(false) }
    FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp),verticalArrangement=Arrangement.spacedBy(0.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick=preview,enabled=canPreview,modifier=Modifier.testTag("preview-design")) {
                ActionGlyph("preview"); Spacer(Modifier.width(6.dp)); Text(if(previewSeconds>0) "Preview · ${previewSeconds}s" else "Preview")
            }
            if(previewSeconds>0) TextButton(onClick=cancelPreview,modifier=Modifier.testTag("cancel-preview")) {
                Text("Cancel")
            }
        }
        Box {
            TextButton(onClick={importMenu=true},enabled=actions.enabled,modifier=Modifier.testTag("editor-import")) {
                ActionGlyph("import"); Spacer(Modifier.width(6.dp)); Text("Import")
            }
            DropdownMenu(expanded=importMenu,onDismissRequest={importMenu=false}) {
                DropdownMenuItem(text={Text("Import image")},leadingIcon={ActionGlyph("image")},onClick={importMenu=false;importImage()})
                DropdownMenuItem(text={Text("Import design")},leadingIcon={ActionGlyph("import")},onClick={importMenu=false;importDesign()})
            }
        }
        if (actions.enabled && profile != null) {
            TextButton(onClick={actions.export(profile)},modifier=Modifier.testTag("editor-export")) {
                ActionGlyph("export"); Spacer(Modifier.width(6.dp)); Text("Export")
            }
            TextButton(onClick={actions.share(profile)},modifier=Modifier.testTag("editor-share")) {
                ActionGlyph("share"); Spacer(Modifier.width(6.dp)); Text("Share")
            }
            TextButton(onClick={actions.remove(profile)},modifier=Modifier.testTag("editor-remove"),
                colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.error)) {
                ActionGlyph("remove"); Spacer(Modifier.width(6.dp)); Text("Remove")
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
@Composable private fun DesignImportActions(enabled:Boolean,importImage:()->Unit,importDesign:()->Unit) {
    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick=importImage,enabled=enabled,modifier=Modifier.testTag("import-image")) { ActionGlyph("image"); Spacer(Modifier.width(8.dp)); Text("Import image") }
        OutlinedButton(onClick=importDesign,enabled=enabled,modifier=Modifier.testTag("import-design")) { ActionGlyph("import"); Spacer(Modifier.width(8.dp)); Text("Import design") }
    }
}

// Match the viewport measured by the scroll modifier itself, not display metrics
// or the dimensions of an outer Scaffold. Preserve the natural height of the
// last item and only supply the space necessary for its top to reach the anchor.
// Measure natural section heights once, with ordinary inter-card spacing.
// No section is stretched, and the final scroll extent is the real content end.
@Composable private fun StudioStageLayout(
    viewport:Int,scroll:ScrollState,horizontal:androidx.compose.ui.unit.Dp,
    vertical:androidx.compose.ui.unit.Dp,spacing:androidx.compose.ui.unit.Dp,
    onGeometry:(StageGeometry)->Unit,content:@Composable ()->Unit
) {
    Layout(content=content,modifier=Modifier.fillMaxSize().testTag("studio-main-scroll")
        .verticalScroll(scroll).padding(horizontal=horizontal,vertical=vertical)) { measurables,constraints ->
        val children=measurables.map { it.measure(constraints.copy(minHeight=0,maxHeight=Constraints.Infinity)) }
        val sizes=children.map { it.height }
        val gap=spacing.roundToPx()
        val stageGeometry=StageGeometry.fromSizes(sizes,gap,vertical.roundToPx(),viewport)
        val width=constraints.constrainWidth(children.maxOfOrNull { it.width } ?: 0)
        val height=constraints.constrainHeight(sizes.sum()+gap*(children.size-1).coerceAtLeast(0))
        layout(width,height) {
            onGeometry(stageGeometry)
            children.forEachIndexed { i,child -> child.placeRelative(0,stageGeometry.anchors[i]) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun StudioBottomBar(progress:Float,activeSection:Screen,select:(Screen)->Unit,expand:(Screen)->Unit) {
    val animated by animateFloatAsState(progress,animationSpec=spring(dampingRatio=.9f,stiffness=380f,visibilityThreshold=.001f),label="Navigation progress")
    val indicator=MaterialTheme.colorScheme.secondaryContainer
    val idle=MaterialTheme.colorScheme.onSurfaceVariant
    val active=MaterialTheme.colorScheme.onSecondaryContainer
    Surface(color=MaterialTheme.colorScheme.surfaceContainer,modifier=Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val segment=maxWidth/4
            val position=animated.coerceIn(0f,3f)
            val morph=sin((position%1f)*Math.PI).toFloat()
            val base=minOf(64.dp,(segment-8.dp).coerceAtLeast(0.dp))
            val pill=base+(segment-base)*.65f*morph
            val height=32.dp-5.dp*morph
            Box(Modifier.offset(x=segment*position+(segment-pill)/2,y=12.dp+(32.dp-height)/2)
                .width(pill).height(height).clip(RoundedCornerShape(50)).background(lerp(indicator,MaterialTheme.colorScheme.primaryContainer,.22f*morph)))
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Screen.entries.forEach { section ->
                    val selected=section==activeSection
                    val weight=(1f-abs(animated-section.ordinal)).coerceIn(0f,1f)
                    Column(Modifier.weight(1f).height(80.dp).clip(RoundedCornerShape(16.dp))
                        .combinedClickable(onClick={select(section)},onDoubleClick={expand(section)},onLongClick={expand(section)},onLongClickLabel="Expand")
                        .testTag("nav-"+section.name).semantics { this.selected=selected },
                        horizontalAlignment=Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(16.dp))
                        Box(Modifier.graphicsLayer { scaleX=1f+.09f*weight;scaleY=scaleX;translationY=-2.dp.toPx()*weight }) {
                            CompositionLocalProvider(LocalContentColor provides lerp(idle,active,weight)) { NavGlyph(section) }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(section.title,style=MaterialTheme.typography.labelMedium,color=lerp(idle,MaterialTheme.colorScheme.onSurface,weight),maxLines=1)
                    }
                }
            }
        }
    }
}

@Composable private fun StudioSection(title:String,subtitle:String,open:()->Unit,reset:(()->Unit)?=null,content:@Composable ColumnScope.()->Unit) {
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
@Composable private fun ActionGlyph(kind:String) {
    val c=LocalContentColor.current
    Canvas(Modifier.size(20.dp)) {
        val w=size.width; val h=size.height
        val stroke=Stroke(1.7.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round)
        fun line(x1:Float,y1:Float,x2:Float,y2:Float)=drawLine(c,Offset(w*x1,h*y1),Offset(w*x2,h*y2),stroke.width,StrokeCap.Round)
        fun rect(x:Float,y:Float,ww:Float,hh:Float)=drawRect(c,Offset(w*x,h*y),Size(w*ww,h*hh),style=stroke)
        when(kind) {
            "reset" -> { drawArc(c,45f,285f,false,Offset(w*.16f,h*.16f),Size(w*.68f,h*.68f),style=stroke);line(.82f,.10f,.82f,.36f);line(.82f,.36f,.56f,.36f) }
            "apply" -> { line(.15f,.51f,.4f,.76f);line(.4f,.76f,.85f,.25f) }
            "preview" -> {
                val path=Path().apply {
                    moveTo(w*.07f,h*.50f)
                    cubicTo(w*.31f,h*.16f,w*.69f,h*.16f,w*.93f,h*.50f)
                    cubicTo(w*.69f,h*.84f,w*.31f,h*.84f,w*.07f,h*.50f)
                    close()
                }
                drawPath(path,c,style=stroke)
                drawCircle(c,w*.125f,style=stroke)
            }
            "shield-alert" -> {
                val path=Path().apply {
                    moveTo(w*.50f,h*.08f);lineTo(w*.86f,h*.23f);lineTo(w*.82f,h*.59f)
                    cubicTo(w*.766667f,h*.73f,w*.66f,h*.84f,w*.50f,h*.92f)
                    cubicTo(w*.34f,h*.84f,w*.233333f,h*.73f,w*.18f,h*.59f)
                    lineTo(w*.14f,h*.23f);close()
                }
                drawPath(path,c,style=stroke)
                line(.5f,.31f,.5f,.56f)
                drawCircle(c,w*.045f,Offset(w*.5f,h*.69f))
            }
            "heart" -> {
                val p=Path().apply {
                    moveTo(w*.5f,h*.85f)
                    cubicTo(w*.16f,h*.63f,w*.06f,h*.44f,w*.17f,h*.26f)
                    cubicTo(w*.27f,h*.10f,w*.43f,h*.16f,w*.5f,h*.31f)
                    cubicTo(w*.57f,h*.16f,w*.73f,h*.10f,w*.83f,h*.26f)
                    cubicTo(w*.94f,h*.44f,w*.84f,h*.63f,w*.5f,h*.85f)
                    close()
                }
                drawPath(p,c,style=stroke)
            }
            "library" -> {
                rect(.12f,.12f,.3f,.3f);rect(.58f,.12f,.3f,.3f)
                rect(.12f,.58f,.3f,.3f);rect(.58f,.58f,.3f,.3f)
            }
            "sparkles" -> {
                val p=Path().apply {
                    moveTo(w*.46f,h*.13f);lineTo(w*.56f,h*.40f);lineTo(w*.83f,h*.5f)
                    lineTo(w*.56f,h*.60f);lineTo(w*.46f,h*.87f);lineTo(w*.36f,h*.60f)
                    lineTo(w*.09f,h*.5f);lineTo(w*.36f,h*.40f);close()
                }
                drawPath(p,c,style=stroke)
                line(.83f,.08f,.83f,.30f);line(.72f,.19f,.94f,.19f)
            }
            "palette" -> {
                val p=Path().apply {
                    moveTo(w*.78f,h*.67f)
                    cubicTo(w*.98f,h*.46f,w*.8f,h*.09f,w*.48f,h*.10f)
                    cubicTo(w*.08f,h*.09f,w*.03f,h*.50f,w*.19f,h*.75f)
                    cubicTo(w*.33f,h*.98f,w*.63f,h*.94f,w*.62f,h*.78f)
                    cubicTo(w*.60f,h*.64f,w*.68f,h*.61f,w*.78f,h*.67f)
                    close()
                }
                drawPath(p,c,style=stroke)
                listOf(.28f to .38f,.46f to .25f,.66f to .31f).forEach { (x,y)->drawCircle(c,w*.055f,Offset(w*x,h*y)) }
            }
            "display" -> { rect(.10f,.15f,.80f,.55f);line(.5f,.70f,.5f,.86f);line(.27f,.86f,.73f,.86f) }
            "target" -> {
                drawCircle(c,w*.30f,style=stroke)
                drawCircle(c,w*.09f)
                line(.5f,.06f,.5f,.20f);line(.5f,.80f,.5f,.94f)
                line(.06f,.5f,.20f,.5f);line(.80f,.5f,.94f,.5f)
            }
            "info" -> { drawCircle(c,w*.39f,style=stroke);drawCircle(c,w*.055f,Offset(w*.5f,h*.31f));line(.5f,.46f,.5f,.73f) }
            "share" -> { line(.26f,.5f,.74f,.24f);line(.26f,.5f,.74f,.76f);listOf(.24f to .5f,.76f to .2f,.76f to .8f).forEach { (x,y)-> drawCircle(c,w*.10f,Offset(w*x,h*y)) } }
            "remove" -> { line(.15f,.26f,.85f,.26f);line(.35f,.14f,.65f,.14f);rect(.25f,.30f,.5f,.58f);line(.43f,.42f,.43f,.76f);line(.57f,.42f,.57f,.76f) }
            "image" -> { rect(.1f,.15f,.8f,.7f);drawCircle(c,w*.08f,Offset(w*.32f,h*.35f));line(.14f,.73f,.43f,.47f);line(.43f,.47f,.64f,.67f);line(.64f,.67f,.86f,.45f) }
            else -> {
                val down=kind=="import"
                line(.5f,.13f,.5f,.67f)
                val y=if(down) .67f else .13f
                val from=if(down) .47f else .33f
                line(.30f,from,.5f,y);line(.70f,from,.5f,y)
                line(.15f,.65f,.15f,.88f);line(.15f,.88f,.85f,.88f);line(.85f,.88f,.85f,.65f)
            }
        }
    }
}
@Composable private fun MiniDivider() { HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=.65f)) }
@Composable private fun SectionLink(title:String,subtitle:String,onClick:()->Unit,icon:String?=null) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick=onClick).padding(vertical=10.dp,horizontal=4.dp),verticalAlignment=Alignment.CenterVertically) {
        val glyph=icon ?: when(title) {
            "Favorites" -> "heart"
            "My designs" -> "library"
            "Suggested" -> "sparkles"
            "Shape & colors" -> "palette"
            "Display scaling" -> "display"
            "Click point" -> "target"
            "App appearance" -> "palette"
            "About" -> "info"
            "Compatibility & credits" -> "info"
            "Reset settings" -> "reset"
            "Factory reset" -> "shield-alert"
            else -> null
        }
        if(glyph!=null) {
            val glyphColor = if (title == "Factory reset") MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant
            CompositionLocalProvider(LocalContentColor provides glyphColor) { ActionGlyph(glyph) }
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
            Text(title,style=MaterialTheme.typography.titleMedium)
            Text(subtitle,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("›",fontSize=26.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
private data class DesignActions(val ids:Set<String>,val enabled:Boolean,
    val export:(SavedPointer)->Unit,val share:(SavedPointer)->Unit,val remove:(SavedPointer)->Unit)
@Composable private fun PointerGrid(entries:List<SavedPointer>,columns:Int,images:LocalImages,favorites:Set<String>,choose:(SavedPointer)->Unit,favorite:(SavedPointer)->Unit,markEnd:Boolean=false,actions:DesignActions?=null) {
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
@Composable private fun NavGlyph(s:Screen) { val c=LocalContentColor.current; Canvas(Modifier.size(24.dp)) { val w=size.width; val h=size.height; val stroke=Stroke(width=w*.085f,cap=StrokeCap.Round,join=StrokeJoin.Round)
    fun line(x1:Float,y1:Float,x2:Float,y2:Float)=drawLine(c,Offset(w*x1,h*y1),Offset(w*x2,h*y2),stroke.width,StrokeCap.Round)
    when(s){Screen.Home->{val p=Path().apply{moveTo(w*.12f,h*.46f);lineTo(w*.5f,h*.12f);lineTo(w*.88f,h*.46f);lineTo(w*.77f,h*.46f);lineTo(w*.77f,h*.88f);lineTo(w*.23f,h*.88f);lineTo(w*.23f,h*.46f);close()};drawPath(p,c,style=stroke)};Screen.Library->{for(i in 0..1)for(j in 0..1)drawRoundRect(c,Offset(w*(.12f+i*.46f),h*(.12f+j*.46f)),Size(w*.32f,h*.32f),androidx.compose.ui.geometry.CornerRadius(w*.06f),style=stroke)};Screen.Editor->{line(.15f,.24f,.85f,.24f);line(.15f,.5f,.85f,.5f);line(.15f,.76f,.85f,.76f);drawCircle(c,w*.10f,Offset(w*.34f,h*.24f));drawCircle(c,w*.10f,Offset(w*.68f,h*.5f));drawCircle(c,w*.10f,Offset(w*.45f,h*.76f))};Screen.Settings->{drawCircle(c,w*.33f,style=stroke);drawCircle(c,w*.12f,style=stroke);for(i in 0..7){val a=i*Math.PI/4;val x=kotlin.math.cos(a).toFloat();val y=kotlin.math.sin(a).toFloat();line(.5f+x*.34f,.5f+y*.34f,.5f+x*.45f,.5f+y*.45f)}} }
} }
@OptIn(ExperimentalFoundationApi::class)
@Composable private fun StudioRail(progress:Float,activeSection:Screen,select:(Screen)->Unit,expand:(Screen)->Unit) {
    val animated by animateFloatAsState(progress,animationSpec=spring(dampingRatio=.9f,stiffness=380f,visibilityThreshold=.001f),label="Navigation progress")
    val active=MaterialTheme.colorScheme.primaryContainer
    val idle=MaterialTheme.colorScheme.onSurfaceVariant
    val selected=MaterialTheme.colorScheme.onPrimaryContainer
    Surface(color=MaterialTheme.colorScheme.surfaceContainerLow,modifier=Modifier.width(88.dp).fillMaxHeight().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical))) {
        Box(contentAlignment=Alignment.Center) {
            Box(Modifier.width(80.dp).height(288.dp)) {
                val position=animated.coerceIn(0f,3f)
                val morph=sin((position%1f)*Math.PI).toFloat()
                val height=60.dp+12.dp*morph
                Box(Modifier.offset(y=72.dp*position+(72.dp-height)/2).align(Alignment.TopCenter)
                    .width(72.dp-8.dp*morph).height(height).clip(RoundedCornerShape(24.dp+8.dp*morph))
                    .background(lerp(active,MaterialTheme.colorScheme.secondaryContainer,.25f*morph)))
                Column {
                    Screen.entries.forEach { s ->
                        val weight=(1f-kotlin.math.abs(animated-s.ordinal)).coerceIn(0f,1f)
                        CompositionLocalProvider(LocalContentColor provides lerp(idle,selected,weight)) {
                            Column(Modifier.fillMaxWidth().height(72.dp).clip(RoundedCornerShape(24.dp))
                                .combinedClickable(onClick={select(s)},onDoubleClick={expand(s)},onLongClick={expand(s)},onLongClickLabel="Expand")
                                .testTag("nav-"+s.name).semantics { this.selected=activeSection==s },
                                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                                Box(Modifier.graphicsLayer { scaleX=1f+.09f*weight;scaleY=scaleX;translationY=-2.dp.toPx()*weight }) { NavGlyph(s) }
                                Text(s.title,style=MaterialTheme.typography.labelMedium,color=LocalContentColor.current)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ExpandButton(section:String,open:()->Unit) {
    TooltipBox(positionProvider=TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip={PlainTooltip { Text("Expand") }},state=rememberTooltipState()) {
        IconButton(onClick=open,modifier=Modifier.semantics { contentDescription="Expand $section" }) {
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
        title={Text("Restore defaults?")},
        text={Text("Your changes to $section will be replaced with the default settings. Saved designs and personal color swatches will not be deleted.")},
        confirmButton={TextButton(onClick={dismiss();reset()}){Text("Restore defaults")}},
        dismissButton={TextButton(onClick=dismiss){Text("Cancel")}})
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ResetButton(section:String,reset:()->Unit) {
    var confirm by remember { mutableStateOf(false) }
    TooltipBox(positionProvider=TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip={PlainTooltip { Text("Restore defaults") }},state=rememberTooltipState()) {
        IconButton(onClick={confirm=true},
            modifier=Modifier.semantics { contentDescription="Restore defaults: $section" }) {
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

@Composable private fun SectionTitle(eyebrow:String,title:String,body:String) { Column(verticalArrangement=Arrangement.spacedBy(6.dp)){Text(eyebrow,color=MaterialTheme.colorScheme.primary,fontSize=12.sp,fontWeight=FontWeight.Bold,letterSpacing=2.sp);Text(title,style=MaterialTheme.typography.displaySmall,fontWeight=FontWeight.SemiBold,letterSpacing=(-1).sp);Text(body,style=MaterialTheme.typography.bodyLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)} }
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
@Composable private fun FeaturePanel(title:String,subtitle:String,body:String) { Panel(title){Text(subtitle,color=MaterialTheme.colorScheme.primary,fontWeight=FontWeight.SemiBold);Text(body,color=MaterialTheme.colorScheme.onSurfaceVariant)} }
@Composable private fun Hero(d:PointerDesign,images:LocalImages,wide:Boolean,labelTag:String?=null) { Card(shape=panelShape,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow),modifier=Modifier.fillMaxWidth()) { Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) { Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){Text("Preview",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f))};Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){listOf(Color(0xfff3f4f6),Color(0xff202124)).forEachIndexed { i,bg -> Box(Modifier.weight(1f).height(if(wide) 232.dp else 170.dp).clip(RoundedCornerShape(20.dp)).background(bg),contentAlignment=Alignment.Center){Canvas(Modifier.matchParentSize()){val step=24.dp.toPx();var x=step/2;while(x<size.width){var y=step/2;while(y<size.height){drawCircle(if(i==0)Color(0xffe0e2e5) else Color(0xff333438),radius=.8.dp.toPx(),center=Offset(x,y));y+=step};x+=step}};PointerPreview(d,images,Modifier.size(if(wide)128.dp else 104.dp));Text(if(i==0)"LIGHT" else "DARK",Modifier.align(Alignment.BottomStart).padding(12.dp),color=if(i==0)Color(0xff546175) else Color(0xffc0c9da),fontSize=10.sp,letterSpacing=1.sp)}}};Text(if(d.imageId==null)"${d.shape.label} · ${d.sizeDp.roundToInt()} dp" else "Imported · ${d.sizeDp.roundToInt()} dp",Modifier.padding(horizontal=6.dp).then(if(labelTag!=null) Modifier.testTag(labelTag) else Modifier),style=MaterialTheme.typography.labelLarge)} } }
@Composable private fun PointerPreview(d:PointerDesign,images:LocalImages,modifier:Modifier) { val bmp by produceState<ImageBitmap?>(null,d,images){value=withContext(Dispatchers.Default){runCatching{PointerRenderer.render(d,3f,images.get(d.imageId)).bitmap.asImageBitmap()}.getOrNull()}};val preview=bmp;if(preview!=null)Image(preview,"Pointer preview",modifier) else Box(modifier,contentAlignment=Alignment.Center){Text("Image missing",style=MaterialTheme.typography.bodySmall)} }
@Composable private fun PointerTile(p:SavedPointer,images:LocalImages,fav:Boolean,onChoose:()->Unit,onFavorite:()->Unit,modifier:Modifier,actions:DesignActions?=null) {
    var menuOpen by remember { mutableStateOf(false) }
    OutlinedCard(modifier=modifier,shape=RoundedCornerShape(22.dp),colors=CardDefaults.outlinedCardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Box(Modifier.fillMaxWidth().height(108.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerLowest)) {
                Box(Modifier.matchParentSize().clickable(onClick=onChoose).semantics{contentDescription="Choose ${p.name}"},contentAlignment=Alignment.Center) {
                    PointerPreview(p.design,images,Modifier.size(66.dp))
                }
                if(actions!=null) Box(Modifier.align(Alignment.TopEnd).padding(2.dp)) {
                    FilledTonalIconButton(onClick={menuOpen=true},enabled=actions.enabled,
                        colors=IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor=MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor=MaterialTheme.colorScheme.onSurfaceVariant),
                        modifier=Modifier.semantics{contentDescription="Actions for ${p.name}"}) {
                        val color=LocalContentColor.current
                        Canvas(Modifier.size(24.dp)) {
                            for(y in listOf(.25f,.5f,.75f)) drawCircle(color,radius=1.8.dp.toPx(),center=Offset(size.width*.5f,size.height*y))
                        }
                    }
                    DropdownMenu(expanded=menuOpen,onDismissRequest={menuOpen=false}) {
                        DropdownMenuItem(text={Text("Export")},leadingIcon={ActionGlyph("export")},onClick={menuOpen=false;actions.export(p)})
                        DropdownMenuItem(text={Text("Share")},leadingIcon={ActionGlyph("share")},onClick={menuOpen=false;actions.share(p)})
                        MiniDivider()
                        DropdownMenuItem(text={Text("Remove",color=MaterialTheme.colorScheme.error)},leadingIcon={CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.error){ActionGlyph("remove")}},onClick={menuOpen=false;actions.remove(p)})
                    }
                }
            }
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(p.name,Modifier.weight(1f).clickable(onClick=onChoose),style=MaterialTheme.typography.titleSmall,maxLines=1)
                IconButton(onClick=onFavorite,modifier=Modifier.semantics{contentDescription=if(fav)"Remove ${p.name} from favorites" else "Favorite ${p.name}"}) {
                    Text(if(fav)"♥" else "♡",color=MaterialTheme.colorScheme.primary,fontSize=24.sp)
                }
            }
        }
    }
}
@OptIn(ExperimentalLayoutApi::class)
@Composable private fun EditorControls(d:PointerDesign,onEdit:(PointerDesign)->Unit,modifier:Modifier=Modifier) { Column(modifier,verticalArrangement=Arrangement.spacedBy(16.dp)){Panel("Shape",reset={onEdit(d.withShape(StudioState().draft.shape))}) {FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){PointerShape.entries.forEach { s -> FilterChip(selected=d.imageId==null&&d.shape==s,onClick={onEdit(d.withShape(s))},label={Text(s.label)})}}};if(d.imageId==null)Panel("Color & outline",reset={val default=StudioState().draft;onEdit(d.copy(fill=default.fill,outline=default.outline,strokeDp=default.strokeDp))}){ColorPicker("Fill",d.fill){onEdit(d.copy(fill=it))};ColorPicker("Outline",d.outline){onEdit(d.copy(outline=it))};ValueSlider("Outline width",d.strokeDp,0f..4f," dp"){onEdit(d.copy(strokeDp=it))}};Panel("Size & visibility",reset={onEdit(d.copy(sizeDp=28f,opacity=1f))}){ValueSlider("Size",d.sizeDp,16f..64f," dp"){onEdit(d.copy(sizeDp=it))};ValueSlider("Transparency",(1f-d.opacity)*100,0f..90f,"%"){onEdit(d.copy(opacity=1f-it/100))}}} }
@Composable private fun ValueSlider(label:String,value:Float,range:ClosedFloatingPointRange<Float>,suffix:String,change:(Float)->Unit) { Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text(label,Modifier.weight(1f));Text(if(suffix==" dp"&&range.endInclusive==4f)"${(value*10).roundToInt()/10f}$suffix" else "${value.roundToInt()}$suffix",color=MaterialTheme.colorScheme.primary,fontWeight=FontWeight.Medium)};Slider(value=value,onValueChange=change,valueRange=range,modifier=Modifier.semantics{contentDescription=label}) }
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
    AlertDialog(onDismissRequest=dismiss,title={Text("$label color")},text={
        Column(Modifier.heightIn(max=560.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            val setPoint: (Float,Float)->Unit={x,y->update((x.coerceIn(0f,1f)*359.99f),1f-y.coerceIn(0f,1f),brightness)}
            val pointHandler by rememberUpdatedState(setPoint)
            val brightnessHandler by rememberUpdatedState<(Float)->Unit>({ y->update(hue,sat,1f-y.coerceIn(0f,1f)) })
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Canvas(Modifier.weight(1f).height(180.dp).clip(RoundedCornerShape(14.dp))
                    .pointerInput(Unit) { detectTapGestures { p->pointHandler(p.x/size.width,p.y/size.height) } }
                    .pointerInput(Unit) { detectDragGestures { change,_->pointHandler(change.position.x/size.width,change.position.y/size.height);change.consume() } }
                    .semantics { contentDescription="Hue and saturation color field" }) {
                    drawRect(Brush.horizontalGradient((0..6).map{Color.hsv((it*60f)%360f,1f,1f)}))
                    drawRect(Brush.verticalGradient(listOf(Color.Transparent,Color.White)))
                    val point=Offset(hue/359.99f*size.width,(1f-sat)*size.height)
                    drawCircle(Color.Black,8.dp.toPx(),point,style=Stroke(4.dp.toPx()))
                    drawCircle(Color.White,8.dp.toPx(),point,style=Stroke(2.dp.toPx()))
                }
                Canvas(Modifier.width(36.dp).height(180.dp).clip(RoundedCornerShape(10.dp))
                    .pointerInput(Unit) { detectTapGestures { p->brightnessHandler(p.y/size.height) } }
                    .pointerInput(Unit) { detectDragGestures { change,_->brightnessHandler(change.position.y/size.height);change.consume() } }
                    .semantics { contentDescription="Brightness" }) {
                    drawRect(Brush.verticalGradient(listOf(Color.hsv(hue,sat,1f),Color.Black)))
                    val y=(1f-brightness)*size.height
                    drawLine(Color.Black,Offset(0f,y),Offset(size.width,y),strokeWidth=5.dp.toPx())
                    drawLine(Color.White,Offset(0f,y),Offset(size.width,y),strokeWidth=2.dp.toPx())
                }
                Column(Modifier.width(42.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.fillMaxWidth().height(83.dp).clip(RoundedCornerShape(10.dp)).background(chosen).border(1.dp,MaterialTheme.colorScheme.outline,RoundedCornerShape(10.dp)).semantics{contentDescription="Selected color"})
                    Box(Modifier.fillMaxWidth().height(83.dp).clip(RoundedCornerShape(10.dp)).background(Color(value)).border(1.dp,MaterialTheme.colorScheme.outline,RoundedCornerShape(10.dp)).clickable{setColor(value)}.semantics{contentDescription="Original color; restore"})
                }
            }
            OutlinedTextField(value=hex,onValueChange={ input->
                val next=input.removePrefix("#").take(6)
                if(next.matches(Regex("[0-9a-fA-F]*"))) {hex=next;if(next.length==6)setColor((0xff000000L or next.toLong(16)).toInt())}
            },label={Text("HEX")},prefix={Text("#")},singleLine=true,isError=!hex.matches(Regex("[0-9a-fA-F]{6}")),modifier=Modifier.fillMaxWidth())
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                listOf(red,green,blue).forEachIndexed { i,channel ->
                    OutlinedTextField(value=channel,onValueChange={editRgb(i,it)},label={Text(listOf("R","G","B")[i])},
                        singleLine=true,isError=(channel.toIntOrNull() ?: -1) !in 0..255,modifier=Modifier.weight(1f),
                        keyboardOptions=KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Number))
                }
            }
            Text("Preset colors",style=MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                palette.forEach { color->Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Color(color))
                    .border(if(color==rgb)3.dp else 1.dp,if(color==rgb)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,RoundedCornerShape(10.dp))
                    .clickable{setColor(color)}.semantics{contentDescription="Color #"+String.format("%06X",color and 0xffffff)}) }
            }
            Text("My colors",style=MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                personal.colors.forEach { color->Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Color(color))
                    .border(if(color==rgb)3.dp else 1.dp,if(color==rgb)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,RoundedCornerShape(10.dp))
                    .combinedClickable(onClick={setColor(color)},onLongClick={personal.remove(color)},onLongClickLabel="Remove saved color")
                    .semantics{contentDescription="Saved color #"+String.format("%06X",color and 0xffffff)}) }
                OutlinedButton(onClick={personal.add(rgb)},enabled=valid&&rgb !in personal.colors,contentPadding=PaddingValues(0.dp),modifier=Modifier.size(40.dp)) { Text("+",fontSize=22.sp,modifier=Modifier.semantics{contentDescription="Save selected color"}) }
            }
            if(personal.colors.isNotEmpty()) Text("Hold a saved color to remove it.",style=MaterialTheme.typography.bodySmall)
            if(reset!=null)TextButton(onClick={confirmDefault=true}){Text("Use default")}
        }
    },confirmButton={TextButton(enabled=valid,onClick={choose((0xff000000L or hex.toLong(16)).toInt())}){Text("Apply color")}},dismissButton={TextButton(onClick=dismiss){Text("Cancel")}})
    if(confirmDefault && reset!=null) ConfirmDefaultsDialog("$label color",{confirmDefault=false},reset)
}
@Composable private fun Precision(d:PointerDesign,images:LocalImages,onEdit:(PointerDesign)->Unit,modifier:Modifier=Modifier){Panel("Click point",reset={onEdit(d.resetHotspot())},modifier=modifier){Text("Move the target to the exact click location.",color=MaterialTheme.colorScheme.onSurfaceVariant);Box(Modifier.size(150.dp).align(Alignment.CenterHorizontally).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceContainerLowest),contentAlignment=Alignment.Center){PointerPreview(d,images,Modifier.fillMaxSize());Canvas(Modifier.fillMaxSize()){val p=Offset(size.width*d.hotspotX,size.height*d.hotspotY);drawCircle(Color.White,7.dp.toPx(),p);drawCircle(Color(0xffd23b57),4.dp.toPx(),p)}};ValueSlider("Horizontal",d.hotspotX*100,0f..99f,"%"){onEdit(d.copy(hotspotX=it/100))};ValueSlider("Vertical",d.hotspotY*100,0f..99f,"%"){onEdit(d.copy(hotspotY=it/100))}} }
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
