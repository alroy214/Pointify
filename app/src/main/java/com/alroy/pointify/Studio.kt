package com.alroy.pointify

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alroy.pointify.core.Appearance
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.core.PresetStyle
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.recoverOperation
import com.alroy.pointify.engine.EngineResult
import com.alroy.pointify.engine.PointerEngine
import com.alroy.pointify.engine.PointerRequests
import com.alroy.pointify.engine.readAvailability
import java.util.UUID
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val LocalAppearance = compositionLocalOf { Appearance() }
internal data class PersonalPalette(
    val colors: List<Int>,
    val add: (Int) -> Unit,
    val remove: (Int) -> Unit
)
internal val LocalPersonalPalette = compositionLocalOf { PersonalPalette(emptyList(), {}, {}) }
internal val panelShape: RoundedCornerShape
    @Composable get() = RoundedCornerShape(
        if (LocalAppearance.current.roundedPanels) 28.dp else 0.dp
    )

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun Studio(
    state: StudioState,
    store: StudioStore,
    images: LocalImages,
    engine: PointerEngine
) {
    val bindings = rememberStudioBindings(state, store, images, engine)
    val actions = rememberStudioActions(bindings)
    val content = StudioContent(bindings, actions)
    val navigation = bindings.navigation
    val snack = remember { SnackbarHostState() }
    StudioStatusEffect(bindings.runtime, snack)
    val keyboard = rememberEditorKeyboard(
        active = navigation.page == Screen.Editor,
        enabled = bindings.runtime.idle,
        undo = bindings.editor::undo,
        redo = bindings.editor::redo,
        save = actions.editorActions::saveCurrent
    )
    StudioScaffold(
        page = navigation.page,
        appearance = state.appearance,
        scrollProgress = navigation.scroll.scrollProgress,
        visibleSection = navigation.scroll.visibleSection,
        previewSeconds = bindings.pointerActions.previewSeconds,
        snackbar = snack,
        onBack = navigation::back,
        onSelect = navigation::select,
        onExpand = navigation::expand
    ) { inset, wide, compact ->
        val problem = bindings.runtime.engineProblem(bindings.available)
        StudioScreenRouter(
            modifier = Modifier.fillMaxSize().padding(inset).then(keyboard),
            navigation = navigation,
            wide = wide,
            compact = compact,
            problem = problem,
            home = { content.Home(wide, problem) },
            library = { content.Library(wide) },
            editor = { anchor -> content.Editor(wide, anchor) },
            settings = { anchor -> content.Settings(anchor) }
        )
    }
    content.Dialogs()
}

private class StudioBindings(
    val state: StudioState,
    val images: LocalImages,
    val engine: PointerEngine,
    val available: Boolean,
    val context: android.content.Context,
    val operations: StudioPersistence,
    val files: StudioFileOperations,
    val editor: StudioEditorState,
    val runtime: StudioRuntimeState,
    val pointerActions: StudioPointerActions,
    val navigation: StudioNavigationState,
    val lifecycle: Lifecycle,
    val transactions: StudioTransactions,
    val scaling: StudioScalingState,
    val dialogs: StudioDialogState,
    val library: StudioLibraryState,
    val display: StudioDisplay
)

@Composable
private fun rememberStudioBindings(
    state: StudioState,
    store: StudioStore,
    images: LocalImages,
    engine: PointerEngine
): StudioBindings {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val operations = remember(store) { StudioPersistence(store) }
    val displayedState = rememberUpdatedState(state)
    val files =
        remember(store, images) { StudioFileOperations(context.applicationContext, store, images) }
    // The Home design is independent of the temporary editor selection.
    val editor =
        rememberSaveable(saver = StudioEditorState.saver(state, images::contains)) {
            StudioEditorState(state)
        }
    val runtime = remember { StudioRuntimeState() }
    val available = rememberEngineAvailable(engine)
    val pointerActions = remember(scope, store, images, engine, context) {
        StudioPointerActions(
            scope,
            store,
            images,
            engine,
            onBusy = { runtime.busy = it },
            onMessage = { runtime.status = it.resolve(context) },
            onError = { runtime.engineError = it?.resolve(context) }
        )
    }
    val navigation = rememberStudioNavigation(
        editor = editor,
        pointerActions = pointerActions,
        canLeave = { runtime.canLeave(pointerActions.isPreviewing) }
    )
    val lifecycle = BindPointerPreviewLifecycle(pointerActions)
    val transactions = remember(scope, context, operations, files, store, engine) {
        StudioTransactions(
            scope,
            operations,
            files,
            store,
            engine,
            { displayedState.value }
        ) { feedback ->
            runtime.status = feedback.resolve(context)
        }
    }
    val scaling = remember { StudioScalingState(state) }
    val dialogs = rememberStudioDialogState()
    val library = rememberStudioLibraryState()
    val display = rememberStudioDisplay(state.densityDisplay, scaling.tablet, scaling.external)
    return StudioBindings(
        state, images, engine, available, context, operations, files, editor, runtime,
        pointerActions, navigation, lifecycle, transactions, scaling, dialogs, library, display
    )
}

private class StudioActions(
    val editorActions: StudioEditorActions,
    val resetActions: StudioResetActions,
    val pointerControls: StudioPointerControls,
    val fileActions: StudioFileActions
)

@Composable
private fun rememberStudioActions(bindings: StudioBindings): StudioActions = with(bindings) {
    val editorActions = StudioEditorActions(
        editor = editor,
        navigation = navigation,
        persistence = operations,
        transactions = transactions,
        profiles = { state.saved },
        enabled = { runtime.idle },
        onSaving = { runtime.savingDesign = it },
        showSaveDialog = { dialogs.save = it }
    )
    val resetActions = StudioResetActions(
        runtime, scaling, editor, editorActions, dialogs, library, navigation,
        operations, transactions, context
    )
    val pointerControls = StudioPointerControls(
        actions = pointerActions,
        editor = editor,
        display = display,
        available = available,
        enabled = { runtime.idle },
        lifecycle = lifecycle,
        currentScreen = { navigation.page }
    )
    val fileActions = rememberStudioFileActions(
        files = files,
        profiles = state.saved,
        enabled = runtime.idle,
        canStart = { runtime.idle },
        onBusy = { runtime.busy = it },
        onMessage = { runtime.status = it },
        onImageImported = editorActions::importImage,
        onDesignImported = {
            library.filter = LibraryFilter.MyDesigns
            navigation.openDetail(Screen.Library)
        },
        onRemove = { profile -> dialogs.removeId = profile.id }
    )
    StudioActions(editorActions, resetActions, pointerControls, fileActions)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
private class StudioContent(
    private val bindings: StudioBindings,
    private val actions: StudioActions
) {
    private val state get() = bindings.state
    private val images get() = bindings.images
    private val engine get() = bindings.engine
    private val available get() = bindings.available
    private val context get() = bindings.context
    private val operations get() = bindings.operations
    private val runtime get() = bindings.runtime
    private val pointerActions get() = bindings.pointerActions
    private val navigation get() = bindings.navigation
    private val scaling get() = bindings.scaling
    private val dialogs get() = bindings.dialogs
    private val library get() = bindings.library
    private val display get() = bindings.display
    private val editorActions get() = actions.editorActions
    private val resetActions get() = actions.resetActions
    private val pointerControls get() = actions.pointerControls
    private val fileActions get() = actions.fileActions
    private val homeDraft get() = bindings.editor.homeDraft.value
    private val draft get() = bindings.editor.draft.value
    private val activeProfileId get() = bindings.editor.activeProfileId.value
    private val previewSeconds get() = pointerActions.previewSeconds
    private val pointerDensity get() = display.pointerDensity
    private val designActions get() = fileActions.designs

    private fun changePreference(action: suspend () -> Unit) =
        bindings.transactions.preference(action)

    @Composable
    fun Home(wide: Boolean, problem: String?) {
        StudioHomeScreen(
            state = state,
            images = images,
            wide = wide,
            homeDraft = homeDraft,
            draft = draft,
            problem = problem,
            busy = runtime.busy,
            canApply = available && !runtime.busy,
            actions = designActions,
            tabletScale = scaling.tablet,
            scale = scaling.external,
            apply = pointerControls::apply,
            edit = editorActions::edit,
            openDetail = navigation::openDetail,
            openLibrary = { selected -> library.open(selected, navigation) },
            choose = editorActions::select,
            favorite = { p -> changePreference { operations.toggleFavorite(p.id) } },
            importImage = { fileActions.importImage() },
            importDesign = { fileActions.importDesign() },
            setRemouse = { enabled -> changePreference { operations.setRemouse(enabled) } },
            showReset = { if (runtime.idle) dialogs.resetOptions = true }
        )
    }

    @Composable
    fun Library(wide: Boolean) {
        StudioLibraryScreen(
            state = state,
            images = images,
            wide = wide,
            filter = library.filter,
            suggestedFilter = library.suggestedFilter,
            onFilter = { library.filter = it },
            onSuggestedFilter = { library.suggestedFilter = it },
            actions = designActions,
            choose = editorActions::select,
            favorite = { p -> changePreference { operations.toggleFavorite(p.id) } },
            importImage = { fileActions.importImage() },
            importDesign = { fileActions.importDesign() }
        )
    }

    @Composable
    fun Editor(wide: Boolean, anchor: (DetailAnchor) -> Modifier) {
        StudioCustomizeScreen(
            draft = draft,
            images = images,
            wide = wide,
            anchor = anchor,
            profile = state.saved.firstOrNull { it.id == activeProfileId },
            hasSavedDesign = activeProfileId != null,
            actions = designActions,
            canApply = available && runtime.idle,
            previewSeconds = previewSeconds,
            reset = resetActions::resetDraft,
            edit = editorActions::edit,
            save = editorActions::saveCurrent,
            saveNew = editorActions::requestSaveNew,
            apply = pointerControls::apply,
            preview = pointerControls::preview,
            cancelPreview = { pointerActions.cancelPreview() },
            importImage = { fileActions.importImage() },
            importDesign = { fileActions.importDesign() },
            extraActions = {
                val editor = bindings.editor
                EditorExtraActions(
                    enabled = runtime.idle,
                    canUndo = editor.history.canUndo,
                    canRedo = editor.history.canRedo,
                    undo = editor::undo,
                    redo = editor::redo,
                    share = { fileActions.shareImage(draft) }
                )
            }
        ) {
            Scaling(anchor)
        }
    }

    @Composable
    private fun Scaling(anchor: (DetailAnchor) -> Modifier) {
        DisplayScalingPanel(
            modifier = anchor(DetailAnchor.Scaling),
            displays = display.displays,
            target = display.target,
            currentDisplayId = display.current?.displayId,
            currentDisplayName = display.current?.name,
            draft = draft,
            density = display.density,
            pointerDensity = pointerDensity,
            external = display.external,
            tabletScale = scaling.tablet,
            scale = scaling.external,
            reset = resetActions::resetProfiles,
            selectDisplay = { id -> changePreference { operations.selectDisplay(id) } },
            changeTabletScale = { scaling.tablet = it },
            commitTabletScale = {
                val selected = scaling.tablet
                changePreference { operations.setTabletScale(selected) }
            },
            changeExternalScale = { scaling.external = it },
            commitExternalScale = {
                val selected = scaling.external
                changePreference { operations.setExternalScale(selected) }
            },
            copyDiagnostics = {
                copyDisplayDiagnostics(context, display, draft, engine)
                runtime.status = context.getString(R.string.status_diagnostics_copied)
            }
        )
    }

    @Composable
    fun Settings(anchor: (DetailAnchor) -> Modifier) {
        StudioSettingsScreen(
            state = state,
            anchor = anchor,
            setRemouse = { enabled -> changePreference { operations.setRemouse(enabled) } },
            canRestore = available && !runtime.busy,
            restore = { dialogs.restore = true },
            changeAppearance = { transform ->
                changePreference { operations.updatePreferences(transform) }
            },
            showAbout = { dialogs.about = true },
            resetSettings = { if (runtime.idle) dialogs.settingsReset = true },
            factoryReset = { if (runtime.idle) dialogs.factoryReset = true }
        )
    }

    @Composable
    fun Dialogs() {
        StudioDialogs(
            showExit = navigation.showExit,
            pageTitle = stringResource(navigation.page.titleRes),
            dismissExit = navigation::dismissExit,
            confirmExit = navigation::confirmExit,
            removeDesign = state.saved.firstOrNull { it.id == dialogs.removeId },
            dismissRemove = { dialogs.removeId = null },
            confirmRemove = { p ->
                dialogs.removeId = null
                editorActions.remove(p.id)
            },
            saveDialog = dialogs.save,
            savedNames = state.saved.map { it.name },
            dismissSave = { dialogs.save = false },
            save = editorActions::saveNew,
            resetOptions = dialogs.resetOptions,
            dismissResetOptions = { dialogs.resetOptions = false },
            showSettingsReset = {
                dialogs.resetOptions = false
                dialogs.settingsReset = true
            },
            showFactoryReset = {
                dialogs.resetOptions = false
                dialogs.factoryReset = true
            },
            confirmSettingsReset = dialogs.settingsReset,
            dismissSettingsReset = { dialogs.settingsReset = false },
            resetSettings = resetActions::resetSettings,
            confirmFactoryReset = dialogs.factoryReset,
            dismissFactoryReset = { dialogs.factoryReset = false },
            factoryReset = resetActions::factoryReset,
            confirmRestore = dialogs.restore,
            dismissRestore = { dialogs.restore = false },
            restore = {
                dialogs.restore = false
                pointerControls.restore()
            },
            about = dialogs.about,
            dismissAbout = { dialogs.about = false },
            versionName = {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName
            },
            busy = runtime.busy,
            savingDesign = runtime.savingDesign
        )
    }
}

internal fun nextMouseDesignName(names: List<String>, format: (Int) -> String): String {
    val used = names.map { it.trim().lowercase(java.util.Locale.ROOT) }.toSet()
    return generateSequence(1) { it + 1 }.map(format)
        .first { it.lowercase(java.util.Locale.ROOT) !in used }
}

/** Coordinates persistence transactions and their feedback, not Compose layout. */
private class StudioTransactions(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val operations: StudioPersistence,
    private val files: StudioFileOperations,
    private val store: StudioStore,
    private val engine: PointerEngine,
    private val displayedState: () -> StudioState,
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
        onSaved: (SavedPointer) -> Unit
    ) {
        launch(R.string.status_save_design_failed, onRunning) {
            val committed = operations.saveDesign(id, name, design)
            // Persistence and the displayed library state are acknowledged separately.
            awaitDisplayedDesign(snapshotFlow { displayedState() }, committed)
            onSaved(committed)
            message(
                if (name ==
                    null
                ) {
                    R.string.status_design_updated
                } else {
                    R.string.status_design_saved
                }
            )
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
            val (result, cleaned) = withContext(NonCancellable) {
                val restored = PointerRequests.factoryReset(store, engine)
                restored to files.clearAll()
            }
            onReset()
            val error = (result as? EngineResult.Failed)?.takeIf {
                engine.readAvailability()
            }?.let {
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
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                recoverOperation(onFailure = { error ->
                    Log.w("Pointify", "Studio transaction failed", error)
                    message(failure)
                }) {
                    coroutineContext.ensureActive()
                    action()
                }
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
        if (!enabled() || !available ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) {
            return
        }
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

/** A destination is data, not a captured UI callback. */
private sealed interface StudioDestination {
    data class Home(val section: Screen?) : StudioDestination
    data class Detail(val screen: Screen, val anchor: DetailAnchor = DetailAnchor.Top) :
        StudioDestination
}

/** Owns navigation transitions and scroll positions independently of the screen layout. */
internal class StudioNavigationState(
    private val screenName: MutableState<String>,
    private val detailAnchor: MutableState<String?>,
    private val sectionName: MutableState<String?>,
    homeScroll: ScrollState,
    editorScroll: ScrollState,
    libraryScroll: ScrollState,
    settingsScroll: ScrollState,
    private val editor: StudioEditorState,
    private val cancelPreview: () -> Unit,
    private val canLeave: () -> Boolean
) {
    val scroll = StudioNavigationScroll(
        detailAnchor,
        sectionName,
        homeScroll,
        editorScroll,
        libraryScroll,
        settingsScroll
    )
    private var pendingExit by mutableStateOf<StudioDestination?>(null)

    val page: Screen get() = Screen.entries.firstOrNull { it.name == screenName.value }
        ?: Screen.Home
    val showExit: Boolean get() = pendingExit != null

    fun openDetail(section: Screen, anchor: DetailAnchor = DetailAnchor.Top) {
        val previous = page
        if (previous == Screen.Editor && section != Screen.Editor) finishEditor()
        if (previous != Screen.Editor && section == Screen.Editor) editor.restoreFromHome()
        detailAnchor.value = anchor.key
        screenName.value = section.name
    }

    fun back() = requestExit(StudioDestination.Home(null))

    fun select(section: Screen) {
        if (page == Screen.Home) {
            sectionName.value = section.name
        } else if (section != page) {
            requestExit(StudioDestination.Home(section))
        }
    }

    fun expand(section: Screen) {
        if (section == Screen.Home) {
            select(section)
        } else if (section != page) {
            requestExit(StudioDestination.Detail(section))
        }
    }

    fun dismissExit() {
        pendingExit = null
    }

    fun confirmExit() {
        val destination = pendingExit ?: return
        pendingExit = null
        leaveEditor(destination)
    }

    fun resetToHome() {
        sectionName.value = Screen.Home.name
        screenName.value = Screen.Home.name
    }

    private fun requestExit(destination: StudioDestination) {
        if (!canLeave()) return
        if (page != Screen.Editor) {
            go(destination)
            return
        }
        cancelPreview()
        if (editor.isDirty) pendingExit = destination else leaveEditor(destination)
    }

    private fun finishEditor() {
        cancelPreview()
        editor.restoreFromHome()
    }

    private fun leaveEditor(destination: StudioDestination) {
        finishEditor()
        go(destination)
    }

    private fun go(destination: StudioDestination) {
        when (destination) {
            is StudioDestination.Home -> {
                sectionName.value = destination.section?.name
                screenName.value = Screen.Home.name
            }
            is StudioDestination.Detail -> openDetail(destination.screen, destination.anchor)
        }
    }
}

internal class StudioNavigationScroll(
    private val detailAnchor: MutableState<String?>,
    private val sectionName: MutableState<String?>,
    val homeScroll: ScrollState,
    private val editorScroll: ScrollState,
    private val libraryScroll: ScrollState,
    private val settingsScroll: ScrollState
) {
    var geometry by mutableStateOf(StageGeometry())
        private set

    val pendingDetail: DetailAnchor? get() = DetailAnchor.fromKey(detailAnchor.value)
    val pendingSection: Screen? get() = Screen.entries.firstOrNull { it.name == sectionName.value }
    val scrollProgress: Float get() = geometry.progress(homeScroll.value)
    val visibleSection: Screen get() = Screen.entries[geometry.active(homeScroll.value)]

    fun updateGeometry(value: StageGeometry) {
        if (geometry != value) geometry = value
    }

    fun detailScroll(screen: Screen): ScrollState = when (screen) {
        Screen.Editor -> editorScroll
        Screen.Library -> libraryScroll
        else -> settingsScroll
    }

    fun completeDetailAnchor() {
        detailAnchor.value = null
    }

    fun completeHomeSection(section: Screen) {
        if (pendingSection == section) sectionName.value = null
    }
}

@Composable
private fun rememberStudioNavigation(
    editor: StudioEditorState,
    pointerActions: StudioPointerActions,
    canLeave: () -> Boolean
): StudioNavigationState {
    val screen = rememberSaveable { mutableStateOf(Screen.Home.name) }
    val detail = rememberSaveable { mutableStateOf<String?>(null) }
    val section = rememberSaveable { mutableStateOf<String?>(null) }
    val homeScroll = rememberScrollState()
    val editorScroll = rememberScrollState()
    val libraryScroll = rememberScrollState()
    val settingsScroll = rememberScrollState()
    val latestCanLeave by rememberUpdatedState(canLeave)
    val navigation =
        remember(editor, pointerActions, homeScroll, editorScroll, libraryScroll, settingsScroll) {
            StudioNavigationState(
                screen, detail, section, homeScroll, editorScroll, libraryScroll, settingsScroll,
                editor, pointerActions::cancelPreview, { latestCanLeave() }
            )
        }
    BackHandler(enabled = navigation.page != Screen.Home, onBack = navigation::back)
    BindHomeSectionScroll(navigation)
    return navigation
}

@Composable
private fun BindHomeSectionScroll(navigation: StudioNavigationState) {
    val page = navigation.page
    val target = navigation.scroll.pendingSection
    val geometry = navigation.scroll.geometry
    val extent = navigation.scroll.homeScroll.maxValue
    LaunchedEffect(navigation, page, target, geometry, extent) {
        // Wait for the scroll modifier to publish the same natural extent.
        val extentReady = geometry.ready && extent != Int.MAX_VALUE && extent == geometry.maxScroll
        if (page == Screen.Home && target != null && extentReady) {
            navigation.scroll.homeScroll.animateScrollTo(geometry.targets[target.ordinal])
            navigation.scroll.completeHomeSection(target)
        }
    }
}

/** Editor commands coordinate the session and persistence; presentation only dispatches events. */
private class StudioEditorActions(
    private val editor: StudioEditorState,
    private val navigation: StudioNavigationState,
    private val persistence: StudioPersistence,
    private val transactions: StudioTransactions,
    private val profiles: () -> List<SavedPointer>,
    private val enabled: () -> Boolean,
    private val onSaving: (Boolean) -> Unit,
    private val showSaveDialog: (Boolean) -> Unit
) {
    fun edit(design: PointerDesign) {
        if (!enabled()) return
        val snapshot = design.validated()
        if (navigation.page == Screen.Editor) {
            editor.edit(snapshot)
        } else {
            editor.draft.value = snapshot
        }
        if (navigation.page == Screen.Home) {
            editor.adjustHome(snapshot)
            val id = editor.homeProfileId.value
            transactions.preference { persistence.adjustHome(snapshot, id) }
        }
    }

    fun select(profile: SavedPointer) {
        if (!enabled()) return
        navigation.openDetail(Screen.Editor)
        val id = profile.id.takeIf { candidate -> profiles().any { it.id == candidate } }
        editor.select(profile.design.validated(), id)
    }

    fun importImage(id: String) {
        // Import completion is delivered while file operations still own the busy flag.
        navigation.openDetail(Screen.Editor)
        editor.importImage(id)
    }

    fun saveCurrent() {
        if (!enabled()) return
        val id = editor.activeProfileId.value
        if (id == null) showSaveDialog(true) else persist(id, null)
    }

    fun requestSaveNew() {
        if (enabled()) showSaveDialog(true)
    }

    fun saveNew(name: String) {
        if (enabled()) persist(UUID.randomUUID().toString(), name)
    }

    fun remove(id: String) {
        if (!enabled()) return
        transactions.removeDesign(id, onSaving) { editor.removeProfile(id) }
    }

    private fun persist(id: String, name: String?) {
        val snapshot = editor.draft.value
        transactions.saveDesign(id, name, snapshot, onSaving) { committed ->
            editor.markSaved(committed.design, committed.id)
            showSaveDialog(false)
        }
    }
}

private class StudioDialogState(
    private val saveState: MutableState<Boolean>,
    private val removeState: MutableState<String?>,
    private val optionsState: MutableState<Boolean>,
    private val settingsState: MutableState<Boolean>,
    private val factoryState: MutableState<Boolean>
) {
    var save by saveState
    var removeId by removeState
    var resetOptions by optionsState
    var settingsReset by settingsState
    var factoryReset by factoryState
    var about by mutableStateOf(false)
    var restore by mutableStateOf(false)
}

@Composable
private fun rememberStudioDialogState(): StudioDialogState {
    val save = rememberSaveable { mutableStateOf(false) }
    val remove = rememberSaveable { mutableStateOf<String?>(null) }
    val options = rememberSaveable { mutableStateOf(false) }
    val settings = rememberSaveable { mutableStateOf(false) }
    val factory = rememberSaveable { mutableStateOf(false) }
    return remember(save, remove, options, settings, factory) {
        StudioDialogState(save, remove, options, settings, factory)
    }
}

private class StudioLibraryState(
    private val filterState: MutableState<String>,
    private val suggestedState: MutableState<String?>
) {
    fun open(selected: LibraryFilter, navigation: StudioNavigationState) {
        filter = selected
        if (selected == LibraryFilter.Suggested) suggestedFilter = null
        navigation.openDetail(Screen.Library)
    }

    var filter: LibraryFilter
        get() = LibraryFilter.entries.firstOrNull { it.name == filterState.value }
            ?: LibraryFilter.All
        set(value) {
            filterState.value = value.name
        }
    var suggestedFilter: PresetStyle?
        get() = PresetStyle.entries.firstOrNull { it.name == suggestedState.value }
        set(value) {
            suggestedState.value = value?.name
        }
}

@Composable
private fun rememberStudioLibraryState(): StudioLibraryState {
    val filter = rememberSaveable { mutableStateOf(LibraryFilter.All.name) }
    val suggested = rememberSaveable { mutableStateOf<String?>(null) }
    return remember(filter, suggested) { StudioLibraryState(filter, suggested) }
}

/** Transient operation feedback and live interaction gates. */
private class StudioRuntimeState {
    var savingDesign by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var status by mutableStateOf<String?>(null)
    var engineError by mutableStateOf<String?>(null)
    val idle: Boolean get() = !busy && !savingDesign

    fun canLeave(previewing: Boolean): Boolean = !savingDesign && (!busy || previewing)

    @Composable
    fun engineProblem(available: Boolean): String? =
        if (available) engineError else stringResource(R.string.error_unsupported_device)
}

@Composable
private fun StudioStatusEffect(runtime: StudioRuntimeState, snackbar: SnackbarHostState) {
    LaunchedEffect(runtime.status) {
        runtime.status?.let {
            snackbar.showSnackbar(it)
            runtime.status = null
        }
    }
}

private class StudioScalingState(initial: StudioState) {
    var external by mutableFloatStateOf(initial.externalScale)
    var tablet by mutableFloatStateOf(initial.tabletScale)

    fun reset(defaults: StudioState = StudioState()) {
        external = defaults.externalScale
        tablet = defaults.tabletScale
    }
}

/** Owns reset orchestration across the independent editor, display and UI states. */
private class StudioResetActions(
    private val runtime: StudioRuntimeState,
    private val scaling: StudioScalingState,
    private val editor: StudioEditorState,
    private val editorActions: StudioEditorActions,
    private val dialogs: StudioDialogState,
    private val library: StudioLibraryState,
    private val navigation: StudioNavigationState,
    private val operations: StudioPersistence,
    private val transactions: StudioTransactions,
    private val context: android.content.Context
) {
    fun resetProfiles() {
        scaling.reset()
        transactions.preference { operations.resetDisplayProfiles() }
    }

    fun resetDraft() {
        editorActions.edit(StudioState().draft)
        resetProfiles()
    }

    fun resetSettings() {
        if (!runtime.idle) return
        transactions.resetSettings({ runtime.busy = it }) {
            dialogs.resetOptions = false
            dialogs.settingsReset = false
        }
    }

    fun factoryReset() {
        if (!runtime.idle) return
        transactions.factoryReset(
            onRunning = {
                runtime.busy = it
                runtime.savingDesign = it
            },
            onReset = {
                val defaults = StudioState()
                editor.reset(defaults.draft)
                scaling.reset(defaults)
                library.filter = LibraryFilter.All
                library.suggestedFilter = null
                dialogs.removeId = null
                navigation.dismissExit()
            },
            onResult = { error ->
                runtime.engineError = error?.resolve(context)
                dialogs.factoryReset = false
                dialogs.resetOptions = false
                navigation.resetToHome()
            }
        )
    }
}
