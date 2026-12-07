package com.alroy.pointify

import androidx.compose.ui.res.stringResource

import androidx.activity.compose.BackHandler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.*
import com.alroy.pointify.engine.*
import kotlinx.coroutines.launch
import java.util.UUID

internal val LocalAppearance = compositionLocalOf { Appearance() }
internal data class PersonalPalette(val colors:List<Int>,val add:(Int)->Unit,val remove:(Int)->Unit)
internal val LocalPersonalPalette = compositionLocalOf { PersonalPalette(emptyList(),{}, {}) }
internal val panelShape: RoundedCornerShape
    @Composable get() = RoundedCornerShape(if (LocalAppearance.current.roundedPanels) 28.dp else 0.dp)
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
    var status by remember { mutableStateOf<String?>(null) }
    var engineError by remember { mutableStateOf<String?>(null) }
    val pointerActions = remember(scope, store, images, engine, context) {
        StudioPointerActions(
            scope, store, images, engine,
            onBusy = { busy = it },
            onMessage = { status = it.resolve(context) },
            onError = { engineError = it?.resolve(context) }
        )
    }
    val previewSeconds = pointerActions.previewSeconds
    fun restoreEditorFromHome() = editor.restoreFromHome()
    fun finishEditor() {
        pointerActions.cancelPreview()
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
        if(savingDesign || (busy && !pointerActions.isPreviewing)) return
        if(page==Screen.Editor) {
            pointerActions.cancelPreview()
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
    val lifecycle = BindPointerPreviewLifecycle(pointerActions)
    val transactions = remember(scope, context, operations, files, store, engine) {
        StudioTransactions(scope, operations, files, store, engine) { feedback ->
            status = feedback.resolve(context)
        }
    }
    fun changePreference(action: suspend () -> Unit) = transactions.preference(action)
    var scale by remember { mutableFloatStateOf(state.externalScale) }
    var tabletScale by remember { mutableFloatStateOf(state.tabletScale) }
    var saveDialog by rememberSaveable { mutableStateOf(false) }
    var removeDesignId by rememberSaveable { mutableStateOf<String?>(null) }
    var about by remember { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf(false) }
    var resetOptions by rememberSaveable { mutableStateOf(false) }
    var confirmSettingsReset by rememberSaveable { mutableStateOf(false) }
    var confirmFactoryReset by rememberSaveable { mutableStateOf(false) }
    var filterId by rememberSaveable { mutableStateOf(LibraryFilter.All.name) }
    val filter = LibraryFilter.entries.firstOrNull { it.name == filterId } ?: LibraryFilter.All
    var suggestedFilterId by rememberSaveable { mutableStateOf<String?>(null) }
    val suggestedFilter = PresetStyle.entries.firstOrNull { it.name == suggestedFilterId }
    val display = rememberStudioDisplay(state.densityDisplay, tabletScale, scale)
    val pointerDensity = display.pointerDensity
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
    fun persistDesign(id: String, name: String?) {
        if (savingDesign || busy) return
        val snapshot = draft
        transactions.saveDesign(id, name, snapshot, { savingDesign = it }) {
            editor.markSaved(snapshot, id)
            saveDialog = false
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
        if (busy || savingDesign) return
        transactions.resetSettings({ busy = it }) {
            resetOptions = false
            confirmSettingsReset = false
        }
    }
    fun factoryReset() {
        if (busy || savingDesign) return
        transactions.factoryReset(
            onRunning = { busy = it; savingDesign = it },
            onReset = {
                val defaults = StudioState()
                editor.reset(defaults.draft)
                scale = defaults.externalScale
                tabletScale = defaults.tabletScale
                filterId = LibraryFilter.All.name
                suggestedFilterId = null
                removeDesignId = null
                pendingExit = null
            },
            onResult = { error ->
                engineError = error?.resolve(context)
                confirmFactoryReset = false
                resetOptions = false
                pendingSection = Screen.Home.name
                screen = Screen.Home.name
            }
        )
    }
    val pointerControls = StudioPointerControls(
        actions = pointerActions,
        editor = editor,
        display = display,
        available = engine.available,
        enabled = { !busy && !savingDesign },
        lifecycle = lifecycle,
        currentScreen = { Screen.valueOf(screen) }
    )
    val fileActions = rememberStudioFileActions(
        files = files,
        profiles = state.saved,
        enabled = !busy && !savingDesign,
        onBusy = { busy = it },
        onMessage = { status = it },
        onImageImported = { id ->
            openDetail(Screen.Editor)
            editor.importImage(id)
        },
        onDesignImported = {
            filterId = LibraryFilter.MyDesigns.name
            openDetail(Screen.Library)
        },
        onRemove = { profile -> removeDesignId = profile.id }
    )
    val designActions = fileActions.designs
    val snack=remember { SnackbarHostState() }
    LaunchedEffect(status) { status?.let { snack.showSnackbar(it); status=null } }
    StudioScaffold(
        page = page,
        appearance = state.appearance,
        scrollProgress = scrollProgress,
        visibleSection = visibleSection,
        previewSeconds = previewSeconds,
        snackbar = snack,
        onBack = ::backToMain,
        onSelect = ::navigate,
        onExpand = { section ->
            if (section == Screen.Home) navigate(section)
            else if (section != page) requestExit { openDetail(section) }
        }
    ) { inset, wide, compact ->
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
                        apply = pointerControls::apply,
                        edit = ::edit,
                        openDetail = ::openDetail,
                        openLibrary = { selected ->
                            filterId = selected.name
                            if (selected == LibraryFilter.Suggested) suggestedFilterId = null
                            openDetail(Screen.Library)
                        },
                        choose = ::selectPointer,
                        favorite = { p -> changePreference { operations.toggleFavorite(p.id) } },
                        importImage = { fileActions.importImage() },
                        importDesign = { fileActions.importDesign() },
                        setRemouse = { enabled -> changePreference { operations.setRemouse(enabled) } },
                        showReset = { if(!busy&&!savingDesign) resetOptions=true }
                    )
            }
            }
        } else key(page) {
            val detailScroll=when(page){Screen.Editor->editorScroll;Screen.Library->libraryScroll;else->settingsScroll}
            StudioDetailLayout(
                modifier = Modifier.fillMaxSize().padding(inset),
                scroll = detailScroll,
                requestedAnchor = pendingDetail,
                onAnchorReached = { pendingDetail = null },
                wide = wide,
                compact = compact
            ) { anchor ->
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
                        onFilter = { filterId = it.name },
                        onSuggestedFilter = { suggestedFilterId = it?.name },
                        actions = designActions,
                        choose = ::selectPointer,
                        favorite = { p -> changePreference { operations.toggleFavorite(p.id) } },
                        importImage = { fileActions.importImage() },
                        importDesign = { fileActions.importDesign() }
                    )
                    Screen.Editor -> StudioCustomizeScreen(
                        draft = draft,
                        images = images,
                        wide = wide,
                        anchor = anchor,
                        profile = state.saved.firstOrNull { it.id==activeProfileId },
                        hasSavedDesign = activeProfileId!=null,
                        actions = designActions,
                        canApply = engine.available&&!busy&&!savingDesign,
                        previewSeconds = previewSeconds,
                        reset = ::resetDraft,
                        edit = ::edit,
                        save = ::saveCurrent,
                        saveNew = {saveDialog=true},
                        apply = pointerControls::apply,
                        preview = pointerControls::preview,
                        cancelPreview = {pointerActions.cancelPreview()},
                        importImage = {fileActions.importImage()},
                        importDesign = {fileActions.importDesign()}
                    ) {
                        DisplayScalingPanel(
                            modifier = anchor("scaling"),
                            displays = display.displays,
                            target = display.target,
                            currentDisplayId = display.current?.displayId,
                            currentDisplayName = display.current?.name,
                            draft = draft,
                            density = display.density,
                            pointerDensity = pointerDensity,
                            external = display.external,
                            tabletScale = tabletScale,
                            scale = scale,
                            reset = ::resetProfiles,
                            selectDisplay = { id -> changePreference { operations.selectDisplay(id) } },
                            changeTabletScale = { tabletScale=it },
                            commitTabletScale = { val selected=tabletScale; changePreference { operations.setTabletScale(selected) } },
                            changeExternalScale = { scale=it },
                            commitExternalScale = { val selected=scale; changePreference { operations.setExternalScale(selected) } },
                            copyDiagnostics = {
                                copyDisplayDiagnostics(context, display, draft, engine)
                                status = context.getString(R.string.status_diagnostics_copied)
                            }
                        )
                    }
                    Screen.Settings -> StudioSettingsScreen(
                        state = state,
                        anchor = anchor,
                        setRemouse = { enabled -> changePreference { operations.setRemouse(enabled) } },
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
    StudioDialogs(
        showExit = pendingExit != null,
        pageTitle = stringResource(page.titleRes),
        dismissExit = { pendingExit=null },
        confirmExit = { val exit=pendingExit; pendingExit=null; exit?.invoke() },
        removeDesign = state.saved.firstOrNull { it.id==removeDesignId },
        dismissRemove = { removeDesignId=null },
        confirmRemove = { p ->
            removeDesignId = null
            transactions.removeDesign(p.id, { savingDesign = it }) {
                editor.removeProfile(p.id)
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
        restore = { confirmRestore=false; pointerControls.restore() },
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


/** Responsive presentation shell; it does not own editor or navigation transitions. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StudioScaffold(
    page: Screen,
    appearance: Appearance,
    scrollProgress: Float,
    visibleSection: Screen,
    previewSeconds: Int,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onSelect: (Screen) -> Unit,
    onExpand: (Screen) -> Unit,
    content: @Composable (PaddingValues, Boolean, Boolean) -> Unit
) {
    val progress = if (page == Screen.Home) scrollProgress else page.ordinal.toFloat()
    val selected = if (page == Screen.Home) visibleSection else page
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= StudioDimensions.WideLayoutBreakpoint
        val rail = wide && !appearance.bottomNavigation
        Row(Modifier.fillMaxSize()) {
            if (rail) StudioRail(progress, selected, select = onSelect, expand = onExpand)
            Scaffold(
                modifier = Modifier.weight(1f),
                snackbarHost = { StudioSnackbar(previewSeconds, snackbar) },
                topBar = { StudioTopBar(page, onBack) },
                bottomBar = {
                    if (!rail) StudioBottomBar(progress, selected, select = onSelect, expand = onExpand)
                }
            ) { inset ->
                content(inset, wide, appearance.compact)
            }
        }
    }
}

@Composable
private fun StudioSnackbar(previewSeconds: Int, snackbar: SnackbarHostState) {
    if (previewSeconds > 0) {
        Snackbar(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(stringResource(R.string.ui_temporary_pointer_preview_the_previous_pointify_pointer_or_system_default_w))
        }
    } else {
        SnackbarHost(snackbar)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StudioTopBar(page: Screen, onBack: () -> Unit) {
    val backDescription = stringResource(R.string.a11y_back)
    CenterAlignedTopAppBar(
        title = {
            Text(
                stringResource(if (page == Screen.Home) R.string.app_name else page.titleRes),
                fontWeight = FontWeight.SemiBold
            )
        },
        navigationIcon = {
            if (page != Screen.Home) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("studio-back").semantics {
                        contentDescription = backDescription
                    }
                ) {
                    StudioVectorIcon(R.drawable.ic_action_back, StudioDimensions.NavigationIcon)
                }
            }
        }
    )
}

/** Coordinates persistence transactions and their feedback, not Compose layout. */
private class StudioTransactions(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val operations: StudioPersistence,
    private val files: StudioFileOperations,
    private val store: StudioStore,
    private val engine: PointerEngine,
    private val onMessage: (PointerFeedback) -> Unit
) {
    fun preference(action: suspend () -> Unit) {
        launch(R.string.status_save_preferences_failed, {}, action)
    }

    fun saveDesign(
        id: String,
        name: String?,
        design: PointerDesign,
        onRunning: (Boolean) -> Unit,
        onSaved: () -> Unit
    ) {
        launch(R.string.status_save_design_failed, onRunning) {
            operations.saveDesign(id, name, design)
            onSaved()
            message(if (name == null) R.string.status_design_updated else R.string.status_design_saved)
        }
    }

    fun removeDesign(id: String, onRunning: (Boolean) -> Unit, onRemoved: () -> Unit) {
        launch(R.string.status_remove_failed, onRunning) {
            operations.removeDesign(id)
            onRemoved()
            message(R.string.status_design_removed)
        }
    }

    fun resetSettings(onRunning: (Boolean) -> Unit, onReset: () -> Unit) {
        launch(R.string.status_settings_reset_failed, onRunning) {
            operations.resetSettings()
            onReset()
            message(R.string.status_settings_reset)
        }
    }

    fun factoryReset(
        onRunning: (Boolean) -> Unit,
        onReset: () -> Unit,
        onResult: (PointerFeedback?) -> Unit
    ) {
        launch(R.string.status_factory_reset_failed, onRunning) {
            val result = PointerRequests.factoryReset(store, engine)
            onReset()
            val cleaned = files.clearAll()
            val error = (result as? EngineResult.Failed)?.takeIf { engine.available }?.let {
                PointerFeedback(R.string.error_restore_system_pointer, it.reason)
            }
            message(
                when {
                    !cleaned -> R.string.status_reset_files_failed
                    error != null -> R.string.status_reset_pointer_failed
                    else -> R.string.status_factory_reset
                }
            )
            onResult(error)
        }
    }

    private fun message(@androidx.annotation.StringRes resource: Int) {
        onMessage(PointerFeedback(resource))
    }

    private fun launch(
        @androidx.annotation.StringRes failure: Int,
        onRunning: (Boolean) -> Unit,
        action: suspend () -> Unit
    ) {
        onRunning(true)
        scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                message(failure)
            } finally {
                onRunning(false)
            }
        }
    }
}

/** Keeps preview observation bound to the actual lifecycle and coordinator instance. */
@Composable
private fun BindPointerPreviewLifecycle(actions: StudioPointerActions): Lifecycle {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, actions) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) actions.cancelPreview()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            actions.cancelPreview()
        }
    }
    return lifecycle
}

/** Converts the current editor selection into native requests without owning layout. */
private class StudioPointerControls(
    private val actions: StudioPointerActions,
    private val editor: StudioEditorState,
    private val display: StudioDisplay,
    private val available: Boolean,
    private val enabled: () -> Boolean,
    private val lifecycle: Lifecycle,
    private val currentScreen: () -> Screen
) {
    fun apply() {
        if (!enabled() || !available) return
        val home = currentScreen() == Screen.Home
        val design = if (home) editor.homeDraft.value else editor.draft.value
        val profileId = if (home) editor.homeProfileId.value else editor.activeProfileId.value
        display.logApply(design)
        actions.apply(PointerRequest(design, display.pointerDensity), profileId) {
            editor.markApplied(design, profileId)
            if (currentScreen() != Screen.Editor) editor.restoreFromHome()
        }
    }

    fun preview() {
        if (!enabled() || !available || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        actions.preview(PointerRequest(editor.draft.value, display.pointerDensity))
    }

    fun restore() {
        if (enabled()) actions.restore()
    }
}

private fun copyDisplayDiagnostics(
    context: android.content.Context,
    display: StudioDisplay,
    design: PointerDesign,
    engine: PointerEngine
) {
    val report = display.diagnostics(design, engine)
    context.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(
        android.content.ClipData.newPlainText("Pointify diagnostics", report)
    )
}
