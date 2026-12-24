package com.alroy.pointify

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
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
import com.alroy.pointify.core.PointerImageSource
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.core.PresetStyle
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.isGeneratedImageLabel
import com.alroy.pointify.core.recoverOperation
import com.alroy.pointify.core.source
import com.alroy.pointify.designer.ExpertEditorPublication
import com.alroy.pointify.designer.LocalAdoptSavedExpertDesign
import com.alroy.pointify.designer.LocalOpenCommunityForExpert
import com.alroy.pointify.designer.LocalRememberExpertEditorPublication
import com.alroy.pointify.designer.adopt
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
    engine: PointerEngine,
    backupRequested: Boolean = false,
    overlay: @Composable () -> Unit = {},
    updatesRequested: Boolean = false,
    onUpdatesRequestHandled: () -> Unit = {},
    onBackupRequestHandled: () -> Unit = {}
) {
    CommunityStudioScope(store, images) {
        StudioSessionContent(
            state,
            store,
            images,
            engine,
            backupRequested,
            onBackupRequestHandled,
            updatesRequested,
            onUpdatesRequestHandled
        )
        overlay()
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun StudioSessionContent(
    state: StudioState,
    store: StudioStore,
    images: LocalImages,
    engine: PointerEngine,
    backupRequested: Boolean,
    onBackupRequestHandled: () -> Unit,
    updatesRequested: Boolean,
    onUpdatesRequestHandled: () -> Unit
) {
    val bindings = rememberStudioBindings(state, store, images, engine)
    val actions = rememberStudioActions(bindings)
    val navigation = bindings.navigation
    val canNavigate = bindings.runtime.canLeave(bindings.pointerActions.isPreviewing)
    val backup = bindings.rememberAccountBackup()
    val account = studioAccountNavigation(navigation, canNavigate, accountBackup = backup)
    val publication = bindings.sessionPublication()
    val content =
        StudioContent(bindings, actions, publication.publisher(communityPublishShortcutAvailable))
    bindings.HandleBackupRequest(
        backupRequested,
        canNavigate,
        account::close,
        onBackupRequestHandled
    )
    bindings.OpenUpdates(updatesRequested, canNavigate, account::close, onUpdatesRequestHandled)
    val snack = remember { SnackbarHostState() }
    StudioStatusEffect(bindings.runtime, snack)
    val keyboard = bindings.EditorKeyboard(!account.showing, actions.editorActions::saveCurrent)
    StudioScaffold(
        page = if (account.showing) Screen.Account else navigation.presentationPage,
        appearance = state.appearance,
        scrollProgress = navigation.scroll.scrollProgress,
        visibleSection = navigation.scroll.visibleSection,
        requestedSection = navigation.scroll.pendingSection.takeIf {
            !account.showing && navigation.page == Screen.Home
        },
        transitioningSection = navigation.scroll.transitioningSection,
        previewSeconds = bindings.pointerActions.previewSeconds,
        snackbar = snack,
        onBack = account::back,
        onSelect = account::select,
        onExpand = account::expand,
        accountAvatar = account.avatar,
        accountContent = account.content
    ) { inset, wide, compact ->
        val problem = bindings.runtime.engineProblem(bindings.engineAvailability)
        CompositionLocalProvider(LocalCursorAnimationAvailable provides bindings.available) {
            StudioScreenRouter(
                modifier = Modifier.fillMaxSize().padding(inset).then(keyboard),
                navigation = navigation,
                wide = wide,
                compact = compact,
                problem = problem,
                home = { content.Home(wide, problem, account.profile) },
                library = { content.Library(wide) },
                editor = { anchor -> content.EditorWithExpertLink(wide, anchor) },
                settings = { anchor ->
                    content.Settings(anchor) { if (!account.showing) backup() }
                },
                community = { StudioFilteredCommunityPage(navigation, publication) }
            )
        }
    }
    content.Dialogs()
    account.LoginPopup()
}

private class StudioBindings(
    val state: StudioState,
    val images: LocalImages,
    val engine: PointerEngine,
    val engineAvailability: StudioEngineAvailability,
    val context: android.content.Context,
    val operations: StudioPersistence,
    val files: StudioFileOperations,
    val editor: StudioEditorState,
    val runtime: StudioRuntimeState,
    val pointerActions: StudioPointerActions,
    val navigation: StudioNavigationState,
    val lifecycle: Lifecycle,
    val transactions: StudioTransactions,
    val dialogs: StudioDialogState,
    val library: StudioLibraryState,
    val display: StudioDisplay
) {
    val available: Boolean get() = engineAvailability == StudioEngineAvailability.Available

    @Composable
    fun sessionPublication() = rememberStudioPublication(
        communityPublishShortcutAvailable,
        navigation.page,
        ::canStagePublication,
        ::openCommunity
    )

    @Composable
    fun rememberAccountBackup(): @Composable () -> Unit =
        rememberStudioAccountBackup(state, { runtime.idle }) { runtime.busy = it }

    @Composable
    fun HandleBackupRequest(
        requested: Boolean,
        canNavigate: Boolean,
        beforeOpen: () -> Unit,
        onHandled: () -> Unit
    ) {
        LaunchedEffect(requested, canNavigate) {
            if (requested && canNavigate) {
                beforeOpen()
                navigation.expand(Screen.Settings, DetailAnchor.Backup)
                onHandled()
            }
        }
    }

    @Composable
    fun OpenUpdates(
        updatesRequested: Boolean,
        canNavigate: Boolean,
        closeAccount: () -> Unit,
        onUpdatesRequestHandled: () -> Unit
    ) {
        LaunchedEffect(updatesRequested, canNavigate) {
            if (updatesRequested && canNavigate) {
                closeAccount()
                navigation.expand(Screen.Settings, DetailAnchor.Updates)
                onUpdatesRequestHandled()
            }
        }
    }

    @Composable
    fun EditorKeyboard(accountClosed: Boolean, onSave: () -> Unit) = rememberEditorKeyboard(
        active = navigation.page == Screen.Editor && accountClosed,
        enabled = runtime.idle,
        undo = editor::undo,
        redo = editor::redo,
        save = onSave
    )

    fun canStagePublication(): Boolean =
        runtime.idle && (navigation.page != Screen.Editor || !editor.isDirty)

    fun openCommunity(): Boolean {
        navigation.expand(Screen.Community)
        return navigation.page == Screen.Community
    }
}

@Composable
private fun rememberStudioBindings(
    state: StudioState,
    store: StudioStore,
    images: LocalImages,
    engine: PointerEngine
): StudioBindings {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val namedSync = rememberUpdatedState(LocalNamedCursorSync.current)
    val operations = remember(store) { StudioPersistence(store) { namedSync.value?.captureSave() } }
    val displayedState = rememberUpdatedState(state)
    val files =
        remember(store, images) {
            StudioFileOperations(context.applicationContext, store, images) {
                namedSync.value?.captureSave()
            }
        }
    // The Home design is independent of the temporary editor selection.
    val editor =
        rememberSaveable(saver = StudioEditorState.saver(state, images::contains)) {
            StudioEditorState(state)
        }
    val runtime = remember { StudioRuntimeState() }
    val engineAvailability = rememberEngineAvailability(engine)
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
    val dialogs = rememberStudioDialogState()
    val library = rememberStudioLibraryState()
    val display = rememberStudioDisplay(state.displayScaleOverrides)
    return StudioBindings(
        state, images, engine, engineAvailability, context, operations, files, editor, runtime,
        pointerActions, navigation, lifecycle, transactions, dialogs, library, display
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
        runtime,
        editor,
        editorActions,
        dialogs,
        library,
        navigation,
        transactions,
        context
    )
    val pointerControls = StudioPointerControls(
        animation = LocalStillImageCursorControls.current,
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
    private val actions: StudioActions,
    private val publish: ((SavedPointer) -> Unit)?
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
    private val designActions get() = fileActions.designs

    @Composable
    fun EditorWithExpertLink(wide: Boolean, anchor: (DetailAnchor) -> Modifier) {
        CompositionLocalProvider(
            LocalOpenCommunityForExpert provides { navigation.expand(Screen.Community) }
        ) {
            Editor(wide, anchor)
        }
    }

    @Composable
    fun Home(
        wide: Boolean,
        problem: StudioPointerMessage?,
        accountProfile: (@Composable () -> Unit)?
    ) {
        StudioHomeScreen(
            state = state,
            images = images,
            wide = wide,
            homeDraft = homeDraft,
            draft = draft,
            problem = problem,
            busy = runtime.busy,
            canApply = available && !runtime.busy,
            actions = designActions.copy(
                quickApply = pointerControls::applySaved,
                canQuickApply = available && runtime.idle,
                appliedProfileId = state.activeProfileId.takeIf { state.lastPointerRequest != null }
            ),
            apply = pointerControls::apply,
            edit = editorActions::edit,
            openDetail = navigation::openDetail,
            openLibrary = { selected -> library.open(selected, navigation) },
            choose = editorActions::select,
            favorite = { p ->
                bindings.transactions.preference { operations.toggleFavorite(p.id) }
            },
            importImage = { fileActions.importImage() },
            importDesign = { fileActions.importDesign() },
            setRemouse = { enabled ->
                bindings.transactions.preference { operations.setRemouse(enabled) }
            },
            canEditNew = canEditNewDesign,
            editNew = ::editNewDesign,
            showReset = { if (runtime.idle) dialogs.resetOptions = true },
            accountProfile = accountProfile
        )
    }

    @Composable
    fun Library(wide: Boolean) {
        val labels = LocalPublishedLibraryResolver.current?.invoke(state.saved).orEmpty()
        val beginShare = LocalBeginStudioVectorShare.current
        val publishFromLibrary: ((SavedPointer) -> Unit)? = if (publish != null &&
            beginShare != null
        ) {
            { profile -> if (runtime.idle) beginShare().invoke(profile) }
        } else {
            null
        }
        CompositionLocalProvider(LocalPublishedLibraryLabels provides labels) {
            LibraryContent(wide, publishFromLibrary)
        }
    }

    @Composable
    private fun LibraryContent(wide: Boolean, publishFromLibrary: ((SavedPointer) -> Unit)?) {
        StudioLibraryScreen(
            state = state,
            images = images,
            wide = wide,
            filter = library.filter,
            suggestedFilter = library.suggestedFilter,
            onFilter = { library.filter = it },
            onSuggestedFilter = { library.suggestedFilter = it },
            actions = designActions.copy(publish = publishFromLibrary),
            choose = editorActions::select,
            favorite = { p ->
                bindings.transactions.preference { operations.toggleFavorite(p.id) }
            },
            importImage = { fileActions.importImage() },
            importDesign = { fileActions.importDesign() },
            canEditNew = canEditNewDesign,
            editNew = ::editNewDesign
        )
    }

    private val canEditNewDesign: Boolean get() = runtime.idle

    private fun editNewDesign() {
        if (canEditNewDesign) navigation.openNewEditor()
    }

    @Composable
    fun Editor(wide: Boolean, anchor: (DetailAnchor) -> Modifier) {
        val editor = bindings.editor
        val gifExport = rememberStudioGifExport(draft, images, runtime.idle) { runtime.status = it }
        val savedProfile = state.saved.firstOrNull { it.id == activeProfileId }
        val matchedProfile = savedProfile?.takeIf { it.design == draft }
        val vectorStatus = editorVectorAction(savedProfile, matchedProfile != null)
        val status = vectorStatus?.label ?: libraryCommunityStatus(matchedProfile)
        val expertReceipt = hasEditorExpertReceipt(matchedProfile)
        val generatedLabel = isGeneratedImageLabel(images.source(draft.imageId), expertReceipt)
        val publishDraft = rememberVectorPublicationAction()
        var expertPublication by remember { mutableStateOf<ExpertEditorPublication?>(null) }
        val expert = expertActions(expertPublication, draft, matchedProfile, expertReceipt, status)
        val share = expert.share ?: publishDraft
        CompositionLocalProvider(
            LocalAdoptSavedExpertDesign provides
                adopt(editorActions::adoptSavedExpert) { expertPublication = null },
            LocalRememberExpertEditorPublication provides { expertPublication = it },
            LocalMicroPointerProfiles provides state.saved
        ) {
            StudioCustomizeScreen(
                draft = draft,
                images = images,
                wide = wide,
                anchor = anchor,
                profile = savedProfile,
                hasSavedDesign = activeProfileId != null,
                actions = designActions.copy(publish = publish),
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
                shareImage = { fileActions.shareImage(draft) },
                exportImage = { fileActions.exportImage(draft) },
                exportAnimation = gifExport,
                publishDraft = share,
                communityBlocker = editorCommunityBlocker(share, matchedProfile, expertReceipt),
                communityStatus = status,
                vectorCommunityState = vectorStatus,
                verifiedGenerated = generatedLabel,
                historyActions = studioStatusHistory(
                    matchedProfile,
                    expertReceipt,
                    EditorCommunityIconContext(status, share, vectorStatus, expert.review),
                    editor,
                    runtime.idle,
                    images
                )
            ) {
                Scaling(anchor)
            }
        }
    }

    private fun editorCommunityBlocker(
        share: (() -> Unit)?,
        profile: SavedPointer?,
        verifiedGenerated: Boolean
    ): Int? = communityShareBlocker(
        hasShareAction = share != null,
        hasSavedAction = profile?.let {
            designActions.copy(publish = publish).publishAction(it)
        } != null,
        hasImage = draft.imageId != null,
        localAuthoring = bindings.editor.localAuthoring,
        imageSource = if (verifiedGenerated) {
            PointerImageSource.Generated
        } else {
            images.source(draft.imageId)
        }
    )

    @Composable
    private fun rememberVectorPublicationAction(): (() -> Unit)? {
        var stagedPublication by remember { mutableStateOf<SavedPointer?>(null) }
        LaunchedEffect(stagedPublication, runtime.idle) {
            val saved = stagedPublication
            if (saved != null && runtime.idle) {
                stagedPublication = null
                publish?.invoke(saved)
            }
        }
        val beginVectorShare = LocalBeginStudioVectorShare.current
        return if (publish != null && bindings.editor.localAuthoring && draft.imageId == null) {
            {
                val direct = beginVectorShare?.invoke()
                editorActions.saveForPublication(context.getString(R.string.ui_design)) {
                    if (direct != null) direct(it) else stagedPublication = it
                }
            }
        } else {
            null
        }
    }

    @Composable
    private fun Scaling(anchor: (DetailAnchor) -> Modifier) {
        DisplayScalingPanel(
            modifier = anchor(DetailAnchor.Scaling),
            draft = draft,
            reset = resetActions::resetProfiles,
            edit = editorActions::edit,
            automaticEnabled = state.adaptiveScalingEnabled,
            openScalingSettings = {
                navigation.expand(Screen.Settings, DetailAnchor.ScalingSettings)
            },
            copyDiagnostics = {
                runtime.status = context.getString(
                    copyDisplayDiagnostics(context, display, draft, engine)
                )
            }
        )
    }

    @Composable
    fun Settings(anchor: (DetailAnchor) -> Modifier, accountBackup: @Composable () -> Unit) {
        StudioSettingsScreen(
            state = state,
            anchor = anchor,
            setRemouse = { enabled ->
                bindings.transactions.preference { operations.setRemouse(enabled) }
            },
            canRestore = available && runtime.idle,
            restoreSupported = available,
            restore = { dialogs.restore = true },
            changeAppearance = { transform ->
                bindings.transactions.preference { operations.updatePreferences(transform) }
            },
            showAbout = { dialogs.about = true },
            resetSettings = { if (runtime.idle) dialogs.settingsReset = true },
            factoryReset = { if (runtime.idle) dialogs.factoryReset = true },
            backupPanel = { modifier ->
                StudioBackupSection(state, modifier, { runtime.idle }, accountBackup) {
                    runtime.busy =
                        it
                }
            }
        )
    }

    @Composable
    fun Dialogs() {
        StudioDialogs(
            showExit = navigation.showExit && !dialogs.save,
            pageTitle = stringResource(navigation.page.titleRes),
            dismissExit = navigation::dismissExit,
            confirmExit = navigation::confirmExit,
            saveAndExit = editorActions::saveAndExit,
            removeDesign = state.saved.firstOrNull { it.id == dialogs.removeId },
            dismissRemove = { dialogs.removeId = null },
            confirmRemove = { p ->
                dialogs.removeId = null
                editorActions.remove(p.id)
            },
            saveDialog = dialogs.save,
            savedNames = state.saved.map { it.name },
            dismissSave = {
                dialogs.save = false
                if (navigation.showExit) navigation.dismissExit()
            },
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
            canRestore = available && runtime.idle,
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
        localAuthoring: Boolean,
        onRunning: (Boolean) -> Unit,
        onSaved: (SavedPointer) -> Unit
    ) {
        launch(R.string.status_save_design_failed, onRunning) {
            val committed = operations.saveDesign(id, name, design, localAuthoring)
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
    private val animation: StillImageCursorControls?,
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
        submit(design, profileId)
    }

    fun applySaved(profile: SavedPointer) {
        if (!enabled() || !available || currentScreen() != Screen.Home) return
        submit(profile.design.validated(), profile.id)
    }

    private fun submit(design: PointerDesign, profileId: String?) {
        display.logApply(design)
        val animate = animation?.takeIf { it.selected(design) }?.let { it::start }
        actions.apply(PointerRequest(design, display.pointerDensity(design)), profileId, animate) {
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
        val design = editor.draft.value
        actions.preview(PointerRequest(design, display.pointerDensity(design)))
    }

    fun restore() {
        if (available && enabled()) actions.restore()
    }
}

/** A destination is data, not a captured UI callback. */
private sealed interface StudioDestination {
    data object NewEditor : StudioDestination
    data class Home(val section: Screen?) : StudioDestination
    data class Detail(val screen: Screen, val anchor: DetailAnchor? = null) :
        StudioDestination
}

/** Owns navigation transitions and scroll positions independently of the screen layout. */
internal class StudioNavigationState(
    private val screenName: MutableState<String>,
    private val detailAnchor: MutableState<String?>,
    private val sectionName: MutableState<String?>,
    private val pendingExitState: MutableState<String?>,
    snapHome: MutableState<Boolean>,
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
        snapHome,
        homeScroll,
        editorScroll,
        libraryScroll,
        settingsScroll
    )
    private var pendingExit: StudioDestination?
        get() {
            val parts = pendingExitState.value?.split('|') ?: return null
            val screen = glassNavigationOrder().firstOrNull { it.name == parts.getOrNull(1) }
            return when (parts.firstOrNull()) {
                "new" -> StudioDestination.NewEditor
                "home" -> StudioDestination.Home(screen)
                "detail" -> screen?.let {
                    StudioDestination.Detail(it, DetailAnchor.fromKey(parts.getOrNull(2)))
                }
                else -> null
            }
        }
        set(destination) {
            pendingExitState.value = when (destination) {
                StudioDestination.NewEditor -> "new"
                is StudioDestination.Home -> "home|${destination.section?.name.orEmpty()}"
                is StudioDestination.Detail ->
                    "detail|${destination.screen.name}|${destination.anchor?.key.orEmpty()}"
                null -> null
            }
        }

    val page: Screen get() = glassNavigationOrder().firstOrNull { it.name == screenName.value }
        ?: Screen.Home
    val presentationPage: Screen
        get() = if (scroll.isPositioningHomeSection) Screen.Community else page
    val showExit: Boolean get() = pendingExit != null

    fun openDetail(section: Screen, anchor: DetailAnchor? = null) {
        val previous = page
        if (previous == Screen.Editor && section != Screen.Editor) finishEditor()
        if (previous != Screen.Editor && section == Screen.Editor) editor.restoreFromHome()
        scroll.cancelHomePositioning()
        sectionName.value = null
        detailAnchor.value = anchor?.key
        screenName.value = section.name
    }

    fun openNewEditor() = requestExit(StudioDestination.NewEditor)

    fun back() = requestExit(StudioDestination.Home(null))

    fun select(section: Screen) {
        if (section == Screen.Community && !COMMUNITY_TABLET_ENABLED) return
        if (page == Screen.Home) {
            sectionName.value = section.name
        } else if (section != page) {
            requestExit(StudioDestination.Home(section))
        }
    }

    fun expand(section: Screen, anchor: DetailAnchor? = null) {
        when {
            section == Screen.Home -> select(section)
            section == Screen.Community && !COMMUNITY_TABLET_ENABLED -> Unit
            page == Screen.Home && section == Screen.Community -> openDetail(section, anchor)
            section != page || anchor != null ->
                requestExit(StudioDestination.Detail(section, anchor))
        }
    }

    fun dismissExit() {
        pendingExit = null
    }

    fun confirmExit() {
        val destination = pendingExit ?: return
        pendingExit = null
        go(destination, restoreEditor = true)
    }

    fun resetToHome() {
        scroll.cancelHomePositioning()
        sectionName.value = Screen.Home.name
        screenName.value = Screen.Home.name
    }

    private fun requestExit(destination: StudioDestination) {
        if (!canLeave()) return
        if (page != Screen.Editor) {
            if (destination == StudioDestination.NewEditor && editor.isDirty) {
                pendingExit = destination
            } else {
                go(destination)
            }
            return
        }
        cancelPreview()
        if (editor.isDirty) pendingExit = destination else go(destination, restoreEditor = true)
    }

    private fun finishEditor() {
        cancelPreview()
        editor.restoreFromHome()
    }

    private fun go(destination: StudioDestination, restoreEditor: Boolean = false) {
        if (restoreEditor) finishEditor()
        when (destination) {
            StudioDestination.NewEditor -> {
                openDetail(Screen.Editor, DetailAnchor.Top)
                editor.select(StudioState().draft, profileId = null, local = true)
            }
            is StudioDestination.Home -> {
                if (page == Screen.Community && destination.section != null) {
                    scroll.prepareHomePositioning()
                } else {
                    scroll.cancelHomePositioning()
                }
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
    private val snapHome: MutableState<Boolean>,
    val homeScroll: ScrollState,
    private val editorScroll: ScrollState,
    private val libraryScroll: ScrollState,
    private val settingsScroll: ScrollState
) {
    var geometry by mutableStateOf(StageGeometry())
        private set

    var transitioningSection by mutableStateOf<Screen?>(null)
        private set

    val isPositioningHomeSection: Boolean get() = snapHome.value
    val pendingDetail: DetailAnchor? get() = DetailAnchor.fromKey(detailAnchor.value)
    val pendingSection: Screen? get() = homeNavigationSections.firstOrNull {
        it.name ==
            sectionName.value
    }
    val scrollProgress: Float get() = geometry.progress(homeScroll.value)
    val visibleSection: Screen get() = homeNavigationSections[geometry.active(homeScroll.value)]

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

    fun prepareHomePositioning() {
        // Force a fresh measurement; the returning Home viewport may have changed.
        geometry = StageGeometry()
        snapHome.value = true
    }

    fun cancelHomePositioning() {
        snapHome.value = false
    }

    suspend fun positionHomeSection(section: Screen, offset: Int) {
        homeScroll.scrollTo(offset)
        if (pendingSection == section) {
            completeHomeSection(section)
            cancelHomePositioning()
        }
    }

    suspend fun animateToHomeSection(section: Screen, offset: Int) {
        if (homeScroll.value == offset) {
            completeHomeSection(section)
            return
        }
        transitioningSection = section
        try {
            homeScroll.animateScrollTo(
                value = offset,
                animationSpec = tween(
                    durationMillis = sectionScrollDurationMillis(
                        homeScroll.value,
                        offset,
                        homeScroll.maxValue
                    ),
                    easing = FastOutSlowInEasing
                )
            )
            completeHomeSection(section)
        } finally {
            transitioningSection = null
        }
    }

    private fun completeHomeSection(section: Screen) {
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
    val pendingExit = rememberSaveable { mutableStateOf<String?>(null) }
    val snapHome = rememberSaveable { mutableStateOf(false) }
    val homeScroll = rememberScrollState()
    val editorScroll = rememberScrollState()
    val libraryScroll = rememberScrollState()
    val settingsScroll = rememberScrollState()
    val latestCanLeave by rememberUpdatedState(canLeave)
    val navigation =
        remember(editor, pointerActions, homeScroll, editorScroll, libraryScroll, settingsScroll) {
            StudioNavigationState(
                screen,
                detail,
                section,
                pendingExit,
                snapHome,
                homeScroll,
                editorScroll,
                libraryScroll,
                settingsScroll,
                editor,
                pointerActions::cancelPreview,
                { latestCanLeave() }
            )
        }
    BackHandler(enabled = navigation.presentationPage != Screen.Home, onBack = navigation::back)
    BindHomeSectionScroll(navigation)
    return navigation
}

@Composable
private fun BindHomeSectionScroll(navigation: StudioNavigationState) {
    val page = navigation.page
    val target = navigation.scroll.pendingSection
    val geometry = navigation.scroll.geometry
    val extent = navigation.scroll.homeScroll.maxValue
    val snap = navigation.scroll.isPositioningHomeSection
    LaunchedEffect(navigation, page, target, geometry, extent, snap) {
        // Wait for the scroll modifier to publish the same natural extent.
        val extentReady = geometry.ready && extent != Int.MAX_VALUE && extent == geometry.maxScroll
        if (page == Screen.Home && target != null && extentReady) {
            val offset = geometry.targets.getOrNull(homeNavigationSections.indexOf(target))
                ?: return@LaunchedEffect
            if (snap) {
                navigation.scroll.positionHomeSection(target, offset)
            } else {
                navigation.scroll.animateToHomeSection(target, offset)
            }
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
        navigation.openDetail(Screen.Editor, DetailAnchor.Top)
        val id = profile.id.takeIf { candidate -> profiles().any { it.id == candidate } }
        editor.select(profile.design.validated(), id, id != null && profile.canPublishFromStudio)
    }

    fun adoptSavedExpert(profile: SavedPointer): Boolean {
        val current = profiles().firstOrNull {
            it.id == profile.id && it.design.imageId == profile.design.imageId
        }?.takeIf { enabled() && profile.design.imageId != null } ?: return false
        select(current)
        return true
    }

    fun importImage(id: String) {
        // Import completion is delivered while file operations still own the busy flag.
        navigation.openDetail(Screen.Editor, DetailAnchor.Top)
        editor.importImage(id)
    }

    fun saveCurrent() {
        if (!enabled()) return
        val id = editor.activeProfileId.value
        if (id == null) showSaveDialog(true) else persist(id, null)
    }

    fun saveForPublication(defaultName: String, onSaved: (SavedPointer) -> Unit) {
        if (!enabled() || !editor.localAuthoring) return
        val snapshot = editor.draft.value.validated()
        if (snapshot.imageId != null) return
        val existing = profiles().firstOrNull { it.canPublishFromStudio && it.design == snapshot }
        if (existing != null) {
            editor.markSaved(existing.design, existing.id)
            onSaved(existing)
        } else {
            val name =
                profiles().firstOrNull { it.id == editor.activeProfileId.value }?.name
                    ?: defaultName
            transactions.saveDesign(
                UUID.randomUUID().toString(),
                name,
                snapshot,
                true,
                onSaving
            ) { committed ->
                editor.markSaved(committed.design, committed.id)
                onSaved(committed)
            }
        }
    }

    fun requestSaveNew() {
        if (enabled()) showSaveDialog(true)
    }

    fun saveAndExit() {
        if (!enabled() || !navigation.showExit) return
        val id = editor.activeProfileId.value
        if (id == null) {
            showSaveDialog(true)
        } else {
            persist(id, null, exitAfterSave = true)
        }
    }

    fun saveNew(name: String) {
        if (enabled()) persist(UUID.randomUUID().toString(), name, navigation.showExit)
    }

    fun remove(id: String) {
        if (!enabled()) return
        transactions.removeDesign(id, onSaving) { editor.removeProfile(id) }
    }

    private fun persist(id: String, name: String?, exitAfterSave: Boolean = false) {
        val snapshot = editor.draft.value
        transactions.saveDesign(id, name, snapshot, editor.localAuthoring, onSaving) { committed ->
            editor.markSaved(committed.design, committed.id)
            showSaveDialog(false)
            if (exitAfterSave) navigation.confirmExit()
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
        // Re-expanding All preserves scroll, but a collection link is an explicit
        // destination. Never reopen it at a row from a previous visit or filter.
        val anchor = if (selected == LibraryFilter.All && selected == filter) {
            null
        } else {
            DetailAnchor.Top
        }
        filter = selected
        if (selected == LibraryFilter.Suggested) suggestedFilter = null
        navigation.openDetail(Screen.Library, anchor)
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
    fun engineProblem(availability: StudioEngineAvailability): StudioPointerMessage? = when {
        engineError != null -> engineError?.let { StudioPointerMessage(it, failure = true) }
        availability == StudioEngineAvailability.PreviewEnablerHelp -> StudioPointerMessage(
            stringResource(R.string.status_system_pointer_enabler_preview),
            failure = false,
            enablerGuide = true
        )
        availability == StudioEngineAvailability.OptionalEnablerHelp -> StudioPointerMessage(
            stringResource(R.string.status_system_pointer_enabler_optional),
            failure = false,
            enablerGuide = true
        )
        availability == StudioEngineAvailability.Unavailable -> StudioPointerMessage(
            stringResource(R.string.status_system_pointer_unavailable),
            failure = false
        )
        else -> null
    }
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

/** Owns reset orchestration across the independent editor, display and UI states. */
private class StudioResetActions(
    private val runtime: StudioRuntimeState,
    private val editor: StudioEditorState,
    private val editorActions: StudioEditorActions,
    private val dialogs: StudioDialogState,
    private val library: StudioLibraryState,
    private val navigation: StudioNavigationState,
    private val transactions: StudioTransactions,
    private val context: android.content.Context
) {
    fun resetProfiles() {
        editorActions.edit(editor.draft.value.withExternalMultiplier(1f))
    }

    fun resetDraft() {
        editorActions.edit(StudioState().draft)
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
