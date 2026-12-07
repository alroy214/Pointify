package com.alroy.pointify

import androidx.compose.ui.res.stringResource

import android.os.Build
import android.content.Intent
import android.content.ClipData
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import androidx.activity.compose.BackHandler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.*
import com.alroy.pointify.engine.*
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.roundToInt

internal data class DisplaySpec(val id:Int,val name:String,val density:Float)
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
    val operations = remember(store) { StudioPersistence(store) }
    val files = remember(store, images) { StudioFileOperations(context.applicationContext, store, images) }
    var screen by rememberSaveable { mutableStateOf(Screen.Home.name) }
    val page=Screen.valueOf(screen)
    val homeScroll=rememberScrollState()
    var geometry by remember { mutableStateOf(StageGeometry()) }
    val editorScroll=rememberScrollState()
    val libraryScroll=rememberScrollState()
    val settingsScroll=rememberScrollState()
    var pendingDetail by rememberSaveable { mutableStateOf<String?>(null) }
    // The Home design is independent of the temporary editor selection.
    val editor = rememberSaveable(saver = StudioEditorState.saver(state, images::contains)) { StudioEditorState(state) }
    var homeDraft by editor.homeDraft
    var homeProfileId by editor.homeProfileId
    var draft by editor.draft
    var activeProfileId by editor.activeProfileId
    var savingDesign by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var previewJob by remember { mutableStateOf<Job?>(null) }
    var previewSeconds by remember { mutableIntStateOf(0) }
    fun restoreEditorFromHome() = editor.restoreFromHome()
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
    val dirty = editor.isDirty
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
    fun changePreference(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                status = context.getString(R.string.status_save_preferences_failed)
            }
        }
    }
    var scale by remember { mutableFloatStateOf(state.externalScale) }
    var tabletScale by remember { mutableFloatStateOf(state.tabletScale) }
    var saveDialog by rememberSaveable { mutableStateOf(false) }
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
            editor.adjustHome(snapshot)
            val id=homeProfileId
            changePreference { operations.adjustHome(snapshot, id) }
        }
    }
    fun selectPointer(p:SavedPointer) {
        if(savingDesign || busy) return
        openDetail(Screen.Editor)
        val snapshot=p.design.validated()
        val id=p.id.takeIf { candidate -> state.saved.any { it.id==candidate } }
        editor.select(snapshot,id)
    }
    fun persistDesign(id:String,name:String?) {
        if(savingDesign || busy) return
        val snapshot=draft
        savingDesign=true
        scope.launch {
            try {
                operations.saveDesign(id,name,snapshot)
                editor.markSaved(snapshot,id)
                saveDialog=false
                status=if(name==null) context.getString(R.string.status_design_updated) else context.getString(R.string.status_design_saved)
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { status=context.getString(R.string.status_save_design_failed) }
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
        changePreference { operations.resetDisplayProfiles() }
    }
    fun resetDraft() { edit(StudioState().draft); resetProfiles() }
    fun resetSettings() {
        if(busy||savingDesign) return
        busy=true
        scope.launch {
            try {
                operations.resetSettings()
                resetOptions=false; confirmSettingsReset=false; status=context.getString(R.string.status_settings_reset)
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { status=context.getString(R.string.status_settings_reset_failed) }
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
                editor.reset(defaults.draft)
                scale=defaults.externalScale; tabletScale=defaults.tabletScale
                filter="All"; suggestedFilter="All styles"; removeDesignId=null; pendingExit=null
                val cleaned = files.clearAll()
                engineError=if(result is EngineResult.Failed && engine.available) context.getString(R.string.error_restore_system_pointer, result.reason) else null
                status=when {
                    !cleaned -> context.getString(R.string.status_reset_files_failed)
                    result is EngineResult.Failed && engine.available -> context.getString(R.string.status_reset_pointer_failed)
                    else -> context.getString(R.string.status_factory_reset)
                }
                confirmFactoryReset=false; resetOptions=false
                pendingSection=Screen.Home.name; screen=Screen.Home.name
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { status=context.getString(R.string.status_factory_reset_failed) }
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
                        editor.markApplied(snapshot,profileId)
                        if(Screen.valueOf(screen)!=Screen.Editor) restoreEditorFromHome()
                        engineError=null
                        status=context.getString(R.string.status_pointer_sent)
                    }
                    is EngineResult.Failed -> engineError=context.getString(R.string.error_apply_pointer, result.reason)
                }
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { engineError=context.getString(R.string.error_apply_pointer, e.message ?: e.javaClass.simpleName) } finally { busy=false }
        }
    }
    fun previewPointer() {
        if (busy || savingDesign || !engine.available ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val request = PointerRequest(draft, pointerDensity)
        busy = true
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var rollbackFailed = false
            try {
                val result = PointerRequests.preview(
                    request, store, images, engine,
                    onTick = { previewSeconds = it },
                    onRollback = { rollback ->
                        rollbackFailed = rollback is EngineResult.Failed
                        if (rollback is EngineResult.Failed) {
                            engineError = context.getString(R.string.error_rollback_pointer, rollback.reason)
                            status = context.getString(R.string.status_preview_rollback_failed)
                        }
                    }
                )
                if (!rollbackFailed) {
                    when (result) {
                        EngineResult.Submitted -> engineError = null
                        is EngineResult.Failed -> engineError = context.getString(R.string.error_preview_pointer, result.reason)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!rollbackFailed) engineError = context.getString(R.string.error_preview_pointer, error.message ?: error.javaClass.simpleName)
            } finally {
                previewSeconds = 0
                busy = false
                previewJob = null
            }
        }
        previewJob = job.takeUnless { it.isCompleted }
    }
    fun restore() {
        if(busy) return; busy=true
        scope.launch { try { when(val r=PointerRequests.restore(store,engine)) {
            EngineResult.Submitted -> { engineError=null; status=context.getString(R.string.status_system_default) }
            is EngineResult.Failed -> engineError=context.getString(R.string.error_restore_pointer, r.reason)
        } } catch(e:CancellationException) { throw e }
        catch(e:Exception) { engineError=context.getString(R.string.error_restore_pointer, e.javaClass.simpleName) } finally { busy=false } }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && !busy && !savingDesign) {
            busy = true
            scope.launch {
                try {
                    val id = files.importImage(uri)
                    openDetail(Screen.Editor)
                    activeProfileId = null
                    draft = draft.copy(imageId = id, hotspotX = .5f, hotspotY = .5f).validated()
                    status = context.getString(R.string.status_image_imported)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    status = error.message ?: context.getString(R.string.status_image_import_failed)
                } finally {
                    busy = false
                }
            }
        }
    }
    var exportProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val profile = state.saved.firstOrNull { it.id == exportProfileId }
        exportProfileId = null
        if (uri != null && profile != null && !busy && !savingDesign) {
            busy = true
            scope.launch {
                try {
                    files.export(profile, uri)
                    status = context.getString(R.string.status_design_exported)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    status = context.getString(R.string.status_export_failed)
                } finally {
                    busy = false
                }
            }
        }
    }
    val profileImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy && !savingDesign) {
            busy = true
            scope.launch {
                try {
                    files.importDesign(uri)
                    status = context.getString(R.string.status_design_imported)
                    filter = "My designs"
                    openDetail(Screen.Library)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    status = context.getString(R.string.error_import_design, error.message ?: context.getString(R.string.error_invalid_file))
                } finally {
                    busy = false
                }
            }
        }
    }
    fun shareProfile(profile: SavedPointer) {
        if (busy || savingDesign) return
        busy = true
        scope.launch {
            try {
                val uri = files.prepareShare(profile)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "application/octet-stream"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newRawUri(profile.name, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(send, context.getString(R.string.share_chooser_title)))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                status = context.getString(R.string.status_share_failed)
            } finally {
                busy = false
            }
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
                        Text(stringResource(R.string.ui_temporary_pointer_preview_the_previous_pointify_pointer_or_system_default_w))
                    }
                } else SnackbarHost(snack)
            },topBar={ CenterAlignedTopAppBar(title={ Text(if(page==Screen.Home) stringResource(R.string.app_name) else stringResource(page.titleRes),fontWeight=FontWeight.SemiBold) },navigationIcon={if(page!=Screen.Home) IconButton(onClick={backToMain()},modifier=Modifier.testTag("studio-back").semantics{contentDescription=context.getString(R.string.a11y_back)}) {
                    val color=LocalContentColor.current
                    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                    Canvas(Modifier.size(24.dp).graphicsLayer { scaleX = if (rtl) -1f else 1f }) {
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
                            StudioHomeScreen(
                                state = state,
                                images = images,
                                wide = wide,
                                homeDraft = homeDraft,
                                draft = draft,
                                problem = if (!engine.available) context.getString(R.string.error_unsupported_device) else engineError,
                                busy = busy,
                                canApply = engine.available&&!busy,
                                actions = designActions,
                                tabletScale = tabletScale,
                                scale = scale,
                                apply = ::apply,
                                edit = ::edit,
                                openDetail = ::openDetail,
                                openLibrary = { selected ->
                                    filter=selected
                                    if(selected=="Suggested") suggestedFilter="All styles"
                                    openDetail(Screen.Library)
                                },
                                choose = ::selectPointer,
                                favorite = { p -> changePreference { operations.toggleFavorite(p.id) } },
                                importImage = { importer.launch("image/*") },
                                importDesign = { profileImporter.launch(arrayOf("*/*")) },
                                setRemouse = { enabled -> changePreference { operations.updatePreferences { it.copy(remouseOnBoot = enabled) } } },
                                showReset = { if(!busy&&!savingDesign) resetOptions=true }
                            )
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
                        val problem = if (!engine.available) context.getString(R.string.error_unsupported_device) else engineError
                        if (problem != null && page in listOf(Screen.Home, Screen.Editor, Screen.Settings)) {
                            Surface(shape=panelShape,color=MaterialTheme.colorScheme.errorContainer) {
                                Text(problem,Modifier.fillMaxWidth().padding(16.dp),color=MaterialTheme.colorScheme.onErrorContainer)
                            }
                        }
                        when(page) {
                            Screen.Home -> Unit
                            Screen.Library -> StudioLibraryScreen(
                                state = state,
                                images = images,
                                wide = wide,
                                filter = filter,
                                suggestedFilter = suggestedFilter,
                                onFilter = { filter = it },
                                onSuggestedFilter = { suggestedFilter = it },
                                actions = designActions,
                                choose = ::selectPointer,
                                favorite = { p -> changePreference { operations.toggleFavorite(p.id) } },
                                importImage = { importer.launch("image/*") },
                                importDesign = { profileImporter.launch(arrayOf("*/*")) }
                            )
                            Screen.Editor -> StudioCustomizeScreen(
                                draft = draft,
                                images = images,
                                wide = wide,
                                anchor = ::anchor,
                                profile = state.saved.firstOrNull { it.id==activeProfileId },
                                hasSavedDesign = activeProfileId!=null,
                                actions = designActions,
                                canApply = engine.available&&!busy&&!savingDesign,
                                previewSeconds = previewSeconds,
                                reset = ::resetDraft,
                                edit = ::edit,
                                save = ::saveCurrent,
                                saveNew = {saveDialog=true},
                                apply = ::apply,
                                preview = ::previewPointer,
                                cancelPreview = {previewJob?.cancel()},
                                importImage = {importer.launch("image/*")},
                                importDesign = {profileImporter.launch(arrayOf("*/*"))}
                            ) {
                                DisplayScalingPanel(
                                    modifier = anchor("scaling"),
                                    displays = displays,
                                    target = target,
                                    currentDisplayId = currentDisplay?.displayId,
                                    currentDisplayName = currentDisplay?.name,
                                    draft = draft,
                                    density = density,
                                    pointerDensity = pointerDensity,
                                    external = external,
                                    tabletScale = tabletScale,
                                    scale = scale,
                                    reset = ::resetProfiles,
                                    selectDisplay = { id -> changePreference { operations.updatePreferences { it.copy(densityDisplay = id) } } },
                                    changeTabletScale = { tabletScale=it },
                                    commitTabletScale = { val selected=tabletScale; changePreference { operations.updatePreferences { it.copy(tabletScale = selected) } } },
                                    changeExternalScale = { scale=it },
                                    commitExternalScale = { val selected=scale; changePreference { operations.updatePreferences { it.copy(externalScale = selected) } } },
                                    copyDiagnostics = {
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
                                        status=context.getString(R.string.status_diagnostics_copied)
                                    }
                                )
                            }
                            Screen.Settings -> StudioSettingsScreen(
                                state = state,
                                anchor = ::anchor,
                                setRemouse = { enabled -> changePreference { operations.updatePreferences { it.copy(remouseOnBoot = enabled) } } },
                                canRestore = engine.available && !busy,
                                restore = { confirmRestore=true },
                                changeAppearance = { transform -> changePreference { operations.updatePreferences(transform) } },
                                showAbout = { about=true },
                                resetSettings = { if(!busy&&!savingDesign) confirmSettingsReset=true },
                                factoryReset = { if(!busy&&!savingDesign) confirmFactoryReset=true }
                            )
                        }
                    }
                    }
                }
            }
        }
    }
    StudioDialogs(
        showExit = pendingExit != null,
        pageTitle = stringResource(page.titleRes),
        dismissExit = { pendingExit=null },
        confirmExit = { val exit=pendingExit; pendingExit=null; exit?.invoke() },
        removeDesign = state.saved.firstOrNull { it.id==removeDesignId },
        dismissRemove = { removeDesignId=null },
        confirmRemove = { p ->
            removeDesignId=null
                savingDesign=true
                scope.launch {
                    try {
                        operations.removeDesign(p.id)
                        editor.removeProfile(p.id)
                        status=context.getString(R.string.status_design_removed)
                    } catch(e:CancellationException) { throw e }
                    catch(e:Exception) { status=context.getString(R.string.status_remove_failed) }
                    finally { savingDesign=false }
                }
        },
        saveDialog = saveDialog,
        savedNames = state.saved.map { it.name },
        dismissSave = { saveDialog=false },
        save = { name -> persistDesign(UUID.randomUUID().toString(),name) },
        resetOptions = resetOptions,
        dismissResetOptions = { resetOptions=false },
        showSettingsReset = { resetOptions=false; confirmSettingsReset=true },
        showFactoryReset = { resetOptions=false; confirmFactoryReset=true },
        confirmSettingsReset = confirmSettingsReset,
        dismissSettingsReset = { confirmSettingsReset=false },
        resetSettings = ::resetSettings,
        confirmFactoryReset = confirmFactoryReset,
        dismissFactoryReset = { confirmFactoryReset=false },
        factoryReset = ::factoryReset,
        confirmRestore = confirmRestore,
        dismissRestore = { confirmRestore=false },
        restore = { confirmRestore=false; restore() },
        about = about,
        dismissAbout = { about=false },
        versionName = { context.packageManager.getPackageInfo(context.packageName,0).versionName },
        busy = busy,
        savingDesign = savingDesign
    )
}

internal fun nextMouseDesignName(names:List<String>):String {
    val used=names.map { it.trim().lowercase(java.util.Locale.ROOT) }.toSet()
    return generateSequence(1) { it+1 }.map { "Mouse Design $it" }
        .first { it.lowercase(java.util.Locale.ROOT) !in used }
}

