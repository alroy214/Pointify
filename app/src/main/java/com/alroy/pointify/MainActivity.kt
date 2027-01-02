package com.alroy.pointify

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.alroy.pointify.core.Appearance
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.ThemeMode
import com.alroy.pointify.core.recoverOperation
import com.alroy.pointify.designer.LocalExpertGifActions
import com.alroy.pointify.designer.PointifyExpertMount
import com.alroy.pointify.engine.AdaptiveScalingService
import com.alroy.pointify.engine.CursorGif
import com.alroy.pointify.notifications.BackupRestoreNotice
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val POINTIFY_PROFILE_MIME = "application/vnd.pointify.profile+json"

class MainActivity : MouseMotionActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(legacyAppLanguageContext(newBase))
    }

    private var backupRequested by mutableStateOf(false)
    private var updatesRequested by mutableStateOf(false)
    private var incomingProfile by mutableStateOf<Uri?>(null)

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        incomingProfile?.let { outState.putString("incomingPointifyProfile", it.toString()) }
        outState.putBoolean("pendingAppUpdates", updatesRequested)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == BackupRestoreNotice.OPEN_BACKUP) {
            backupRequested = true
            updatesRequested = false
        } else if (
            intent.action == ForegroundUpdateChecks.OPEN_UPDATES &&
            ForegroundUpdateChecks.canOpen(this)
        ) {
            updatesRequested = true
            backupRequested = false
        }
        profileFromIntent(intent)?.let { incomingProfile = it }
    }

    private val gifTrial = GifTrialController(this)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restoreLaunchRequests(savedInstanceState)
        enableEdgeToEdge()
        val model = ViewModelProvider(this)[StudioViewModel::class.java]
        observeDisplayScaling(model)
        observeForegroundUpdates()
        setStudioContent {
            val state by model.state.collectAsStateWithLifecycle()
            val dark = when (state?.theme) {
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
                else -> isSystemInDarkTheme()
            }
            val wallpaperActive =
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && state?.dynamic == true
            val scheme = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && wallpaperActive -> if (dark) {
                    dynamicDarkColorScheme(this)
                } else {
                    dynamicLightColorScheme(this)
                }
                dark -> pointifyDarkScheme()
                else -> pointifyLightScheme()
            }
            val appearance = state?.appearance ?: Appearance()
            val density = LocalDensity.current
            val palette = PersonalPalette(
                colors = state?.customColors.orEmpty(),
                add = model::addColor,
                remove = model::removeColor
            )
            CompositionLocalProvider(
                LocalDensity provides
                    Density(
                        density.density * appearance.uiScale,
                        density.fontScale * appearance.textScale
                    ),
                LocalAppearance provides appearance,
                LocalPersonalPalette provides palette,
                LocalAppLanguageHost provides this
            ) {
                MaterialTheme(
                    colorScheme = customizedColors(
                        scheme,
                        appearance,
                        wallpaperColors = wallpaperActive
                    )
                ) {
                    Surface(Modifier.fillMaxSize()) {
                        PrivateExpertContent(state, model)
                    }
                }
            }
        }
    }

    private fun restoreLaunchRequests(savedInstanceState: Bundle?) {
        backupRequested =
            savedInstanceState == null && intent.action == BackupRestoreNotice.OPEN_BACKUP
        val requested = savedInstanceState?.getBoolean("pendingAppUpdates")
            ?: (intent.action == ForegroundUpdateChecks.OPEN_UPDATES)
        updatesRequested = ForegroundUpdateChecks.canOpen(this) && requested
        incomingProfile = restoredProfileImport(savedInstanceState, intent)
    }

    @Composable
    private fun ProfileImportConfirmation(uri: Uri, model: StudioViewModel) {
        val namedSync = LocalNamedCursorSync.current
        AlertDialog(
            onDismissRequest = { incomingProfile = null },
            title = { Text(getString(R.string.external_pointify_import_title)) },
            text = { Text(getString(R.string.external_pointify_import_message)) },
            dismissButton = {
                TextButton(onClick = { incomingProfile = null }) {
                    Text(getString(android.R.string.cancel))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    incomingProfile = null
                    importOpenedProfile(uri, model, namedSync?.captureSave())
                }) { Text(getString(R.string.external_pointify_import_action)) }
            }
        )
    }

    private fun importOpenedProfile(
        uri: Uri,
        model: StudioViewModel,
        sync: (suspend (SavedPointer) -> Unit)?
    ) {
        lifecycleScope.launch {
            val importer = StudioFileImporter(applicationContext, model.store, model.images)
            recoverOperation<Unit>(onFailure = {
                showProfileImportStatus(
                    this@MainActivity,
                    R.string.error_import_design,
                    Toast.LENGTH_LONG
                )
            }) {
                importer.importPointifyProfile(uri, sync)
                showProfileImportStatus(
                    this@MainActivity,
                    R.string.status_design_imported,
                    Toast.LENGTH_SHORT
                )
            }
        }
    }

    @Composable
    private fun PrivateExpertContent(state: StudioState?, model: StudioViewModel) {
        val still = remember(model) {
            val controller = ActiveStillPointerController(this, model)
            lateinit var controls: StillImageCursorControls
            controls = StillImageCursorControls(
                startCursor = controller::start,
                startMode = controller::start,
                stop = { key ->
                    lifecycleScope.launch {
                        recoverOperation<Unit>(onFailure = {
                            Toast.makeText(
                                this@MainActivity,
                                R.string.error_rollback_pointer,
                                Toast.LENGTH_LONG
                            ).show()
                        }) { if (controls.isOff(key)) controller.stop(key) }
                    }
                },
                onSelected = { key ->
                    lifecycleScope.launch {
                        recoverOperation<Unit>(onFailure = {
                            Toast.makeText(
                                this@MainActivity,
                                R.string.status_pointer_animation_static,
                                Toast.LENGTH_LONG
                            ).show()
                        }) {
                            controller.startIfApplied(key) { controls.mode(it.design) }
                        }
                    }
                }
            )
            controls
        }
        val action = remember(model) { gifTrial.expertActions(model) }
        val importedTrial: (suspend (CursorGif.Clip) -> Boolean)? =
            if (gifTrial.available()) {
                { clip ->
                    val current = model.store.states.first()
                    val request = PointerRequest(current.draft, resources.displayMetrics.density)
                    gifTrial.begin(clip, request, model, gifTrial::available)
                }
            } else {
                null
            }
        CompositionLocalProvider(
            LocalExpertGifActions provides action,
            LocalStillImageCursorControls provides still,
            LocalImportedGifTrial provides importedTrial
        ) {
            PointifyExpertMount { StudioContent(state, model) }
        }
    }

    @Composable
    private fun StudioContent(state: StudioState?, model: StudioViewModel) {
        Box(Modifier.fillMaxSize()) {
            if (state == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            } else {
                Content(state, model)
            }
        }
    }

    private fun observeDisplayScaling(model: StudioViewModel) {
        if (AdaptiveScalingService.isSupported()) {
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    combine(
                        model.store.states.distinctUntilChangedBy {
                            Triple(
                                it.lastPointerRequest,
                                it.adaptiveScalingEnabled,
                                it.displayScaleOverrides
                            )
                        },
                        AdaptiveScalingService.displayChanges(this@MainActivity)
                    ) { state, _ -> state }.collect { state ->
                        AdaptiveScalingService.startIfNeeded(this@MainActivity, state)
                    }
                }
            }
        }
    }

    @Composable
    private fun Content(state: StudioState, model: StudioViewModel) {
        BackgroundWorkNotificationHost {
            Studio(
                state,
                model.store,
                model.images,
                model.engine,
                backupRequested = backupRequested,
                updatesRequested = updatesRequested,
                onUpdatesRequestHandled = { updatesRequested = false },
                overlay = { incomingProfile?.let { ProfileImportConfirmation(it, model) } }
            ) { backupRequested = false }
        }
    }
}

/** Keep Android's live default pointer rather than Compose's explicit stock arrow.
 * Since API 35 the platform distinguishes a default (null) from TYPE_ARROW.
 * Never cache, render, reapply, or restore a global pointer here. Text, hand,
 * drag, custom icons and non-mouse input still use the platform's own resolution.
 */
internal class StudioPointerHost(context: Context) : FrameLayout(context) {
    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): PointerIcon? {
        val resolved = super.onResolvePointerIcon(event, pointerIndex) ?: return null
        val supportsNativeMouseDefault =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
                event.isFromSource(InputDevice.SOURCE_MOUSE)
        return if (
            supportsNativeMouseDefault &&
            event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_MOUSE &&
            resolved == PointerIcon.getSystemIcon(context, PointerIcon.TYPE_ARROW)
        ) {
            null
        } else {
            resolved
        }
    }
}

private fun MainActivity.setStudioContent(content: @Composable () -> Unit) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
        setContent(content = content)
        return
    }
    // ComponentActivity.setContentView installs its lifecycle, saved-state and
    // ViewModel owners on the decor. ComposeView inherits the same owners and
    // insets through a single transparent, full-window parent.
    val compose = ComposeView(this).apply { setContent(content) }
    val host = StudioPointerHost(this).apply {
        addView(compose, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }
    setContentView(host, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
}

private fun MainActivity.observeForegroundUpdates() {
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.RESUMED) {
            ForegroundUpdateChecks.observe(this@observeForegroundUpdates)
        }
    }
}

private fun profileFromIntent(input: Intent): Uri? {
    if (input.action != Intent.ACTION_VIEW || input.type != POINTIFY_PROFILE_MIME) return null
    return input.data?.takeIf(::isProfileContentUri)
}

private fun isProfileContentUri(uri: Uri): Boolean =
    uri.scheme == "content" && !uri.authority.isNullOrBlank()

private fun restoredProfileImport(savedState: Bundle?, intent: Intent): Uri? =
    if (savedState == null) {
        profileFromIntent(intent)
    } else {
        savedState.getString("incomingPointifyProfile")
            ?.let(Uri::parse)
            ?.takeIf(::isProfileContentUri)
    }

private fun showProfileImportStatus(context: Context, message: Int, duration: Int) {
    Toast.makeText(context, message, duration).show()
}
