package com.alroy.pointify

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.alroy.pointify.core.Appearance
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.ThemeMode
import com.alroy.pointify.core.recoverOperation
import com.alroy.pointify.designer.LocalExpertGifActions
import com.alroy.pointify.designer.PointifyExpertMount
import com.alroy.pointify.engine.AdaptiveScalingService
import com.alroy.pointify.engine.CursorGif
import com.alroy.pointify.engine.PointerRequests
import com.alroy.pointify.notifications.BackupRestoreNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(legacyAppLanguageContext(newBase))
    }

    private var backupRequested by mutableStateOf(false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == BackupRestoreNotice.OPEN_BACKUP) backupRequested = true
    }

    private val gifTrial = GifTrialController(this)
    private var gifImport: Job? = null
    private val gifPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) startGifTrial(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        backupRequested =
            savedInstanceState == null && intent.action == BackupRestoreNotice.OPEN_BACKUP
        enableEdgeToEdge()
        val model = ViewModelProvider(this)[StudioViewModel::class.java]
        observeDisplayScaling(model)
        setContent {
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

    @Composable
    private fun PrivateExpertContent(state: StudioState?, model: StudioViewModel) {
        val still = remember(model) {
            val controller = ActiveStillPointerController(this, model)
            lateinit var controls: StillImageCursorControls
            controls = StillImageCursorControls(
                startCursor = controller::start,
                stop = { key ->
                    lifecycleScope.launch {
                        recoverOperation<Unit>(onFailure = {
                            Toast.makeText(
                                this@MainActivity,
                                R.string.error_rollback_pointer,
                                Toast.LENGTH_LONG
                            ).show()
                        }) { controller.stop(key) }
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
                            controller.startIfApplied(key) { controls.selected(it.design) }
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
            LocalCursorAnimationAvailable provides remember(model) { model.engine.available },
            LocalImportedGifTrial provides importedTrial
        ) {
            PointifyExpertMount { StudioWithGifTrial(state, model) }
        }
    }

    @Composable
    private fun StudioWithGifTrial(state: StudioState?, model: StudioViewModel) {
        Box(Modifier.fillMaxSize()) {
            if (state == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            } else {
                Content(state, model)
                if (gifTrial.available()) GifTrialButton(Modifier.align(Alignment.TopEnd), model)
            }
        }
    }

    @Composable
    private fun GifTrialButton(modifier: Modifier, model: StudioViewModel) {
        val active by PointerRequests.gifRequests.state.collectAsStateWithLifecycle()
        if (active?.continuous == true) return
        val label = if (active == null) "Experimental: Apply GIF" else "Stop GIF trial"
        Button(onClick = { onGifTrialClick(active, model) }, modifier = modifier) {
            Text(label)
        }
    }

    private fun onGifTrialClick(session: PointerRequests.GifSession?, model: StudioViewModel) {
        if (session != null) {
            lifecycleScope.launch {
                runGifOperation {
                    PointerRequests.gifRequests.end(session, model.store, model.images)
                }
            }
        } else if (gifImport?.isActive == true) {
            gifImport?.cancel()
        } else {
            gifPicker.launch(arrayOf("image/gif"))
        }
    }

    private fun startGifTrial(uri: Uri) {
        if (!gifTrial.available()) return
        gifImport?.cancel()
        gifImport = lifecycleScope.launch {
            runGifOperation {
                val model = ViewModelProvider(this@MainActivity)[StudioViewModel::class.java]
                val state = model.store.states.first()
                val clip = withContext(Dispatchers.IO) {
                    requireNotNull(contentResolver.openInputStream(uri)).use(CursorGif::decode)
                }
                val request = PointerRequest(state.draft, resources.displayMetrics.density)
                check(gifTrial.begin(clip, request, model, gifTrial::available)) {
                    "GIF trial could not start"
                }
            }
        }
    }

    private suspend fun runGifOperation(operation: suspend () -> Unit) {
        recoverOperation(onFailure = { failure ->
            Toast.makeText(this, failure.message ?: "GIF trial failed", Toast.LENGTH_LONG).show()
        }) {
            operation()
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
        Studio(
            state,
            model.store,
            model.images,
            model.engine,
            backupRequested = backupRequested
        ) { backupRequested = false }
    }
}
