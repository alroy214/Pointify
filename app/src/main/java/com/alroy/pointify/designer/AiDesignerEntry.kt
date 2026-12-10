package com.alroy.pointify.designer

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alroy.pointify.EditorToolButton
import com.alroy.pointify.R
import com.alroy.pointify.StudioGlyph
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

internal val LocalExpertRasterBackend = staticCompositionLocalOf<ExpertRasterBackend?> { null }

/** Session exists only while the editor is visible and started. */
@Composable
internal fun AiDesignerEntry(
    images: LocalImages,
    enabled: Boolean,
    edit: (PointerDesign) -> Unit,
    createProvider: () -> DesignerProvider = ::createBasicDesignerProvider
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val started = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val provisioning = LocalExpertLabSetup.current?.ready == false
    // Preserve the wrapping toolbar's height while acquiring or suspending the AI session.
    // The system picker may stop the Activity. Keep provisioning mounted, not the Nano session.
    if (!started && !provisioning) {
        DesignerActionButton(enabled = false, open = {})
        return
    }
    val expertBackend = LocalExpertRasterBackend.current
    val expert = remember(expertBackend) { ExpertRasterSession(expertBackend) }
    var session by remember { mutableStateOf<DesignerSession?>(null) }
    LaunchedEffect(started) {
        if (!started) return@LaunchedEffect
        val next = DesignerSession(createProvider())
        try {
            // Resolve availability before enabling the tool, not before measuring it.
            next.check()
            if (next.state.value.phase == DesignerPhase.UNAVAILABLE) return@LaunchedEffect
            session = next
            awaitCancellation()
        } finally {
            session = null
            next.close()
        }
    }
    DesignerLauncher(session, expert, images, enabled, edit)
}

private fun createBasicDesignerProvider(): DesignerProvider =
    BasicDesignerSelector(createNanoProvider())

private fun createNanoProvider(): DesignerProvider? = try {
    NanoDesignerProvider()
} catch (_: Exception) {
    null
} catch (_: LinkageError) {
    null
}

@Composable
private fun DesignerLauncher(
    session: DesignerSession?,
    expert: ExpertRasterSession,
    images: LocalImages,
    enabled: Boolean,
    edit: (PointerDesign) -> Unit
) {
    val basicState =
        session?.state?.collectAsState()?.value ?: DesignerState(DesignerPhase.UNAVAILABLE)
    var open by remember { mutableStateOf(false) }
    var expertMode by remember { mutableStateOf(false) }
    val basicAvailable = basicState.phase != DesignerPhase.UNAVAILABLE
    val dismiss = { open = false }
    val canOpen = basicAvailable || expert.available
    DesignerActionButton(enabled = enabled && canOpen, open = { open = true })
    if (open && canOpen) {
        Dialog(
            onDismissRequest = dismiss,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false
            )
        ) {
            if (expert.available && (expertMode || !basicAvailable)) {
                key(expert) {
                    ExpertDesignerContent(
                        expert,
                        images,
                        enabled,
                        edit,
                        dismiss,
                        if (basicAvailable) {
                            { expertMode = false }
                        } else {
                            null
                        },
                        nanoSession = session?.takeIf {
                            !it.guided &&
                                basicState.phase == DesignerPhase.READY
                        }
                    )
                }
            } else if (session != null) {
                BasicDesignerContent(
                    session,
                    basicState,
                    images,
                    enabled,
                    edit,
                    dismiss,
                    if (expert.available) {
                        { expertMode = true }
                    } else {
                        null
                    }
                )
            }
        }
    }
}

@Composable
private fun DesignerActionButton(enabled: Boolean, open: () -> Unit) {
    EditorToolButton(
        label = stringResource(R.string.designer_action),
        glyph = StudioGlyph.Sparkles,
        enabled = enabled,
        onClick = open,
        accent = true
    )
}

@Composable
private fun BasicDesignerContent(
    session: DesignerSession,
    state: DesignerState,
    images: LocalImages,
    enabled: Boolean,
    edit: (PointerDesign) -> Unit,
    dismiss: () -> Unit,
    openExpert: (() -> Unit)?
) {
    var description by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var generation by remember { mutableStateOf<Job?>(null) }
    DesignerSheet(
        session = session,
        state = state,
        images = images,
        description = description,
        changeDescription = {
            if (session.guided && description != it) session.clearCandidate()
            description = it
        },
        clear = {
            description = ""
            session.clearCandidate()
        },
        launchAction = { action -> scope.launch { action() } },
        generate = { text ->
            if (generation?.isActive != true) generation = scope.launch { session.generate(text) }
        },
        openExpert = openExpert,
        dismiss = dismiss,
        use = {
            if (enabled) {
                edit(it)
                session.clearCandidate()
                dismiss()
            }
        }
    )
}

@Composable
private fun DesignerSheet(
    session: DesignerSession,
    state: DesignerState,
    images: LocalImages,
    description: String,
    changeDescription: (String) -> Unit,
    clear: () -> Unit,
    launchAction: (suspend () -> Unit) -> Unit,
    generate: (String) -> Unit,
    openExpert: (() -> Unit)?,
    dismiss: () -> Unit,
    use: (PointerDesign) -> Unit
) {
    val fields = rememberSaveableStateHolder()
    BoxWithConstraints(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(12.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().heightIn(max = maxHeight),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column {
                DesignerHeader(dismiss)
                Column(
                    Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(
                        rememberScrollState()
                    )
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (state.phase != DesignerPhase.READY) openExpert?.let { DesignerExpert(it) }
                    when (state.phase) {
                        DesignerPhase.DOWNLOAD_REQUIRED ->
                            DesignerModelSetup(dismiss) { launchAction { session.download() } }
                        DesignerPhase.DOWNLOADING,
                        DesignerPhase.GENERATING,
                        DesignerPhase.CHECKING -> {
                            DesignerProgress(state, dismiss) { launchAction { session.check() } }
                        }
                        DesignerPhase.READY -> fields.SaveableStateProvider(
                            "designer-fields"
                        ) {
                            DesignerPrompt(
                                state.candidate,
                                images,
                                description,
                                changeDescription,
                                clear,
                                openExpert,
                                guided = session.guided,
                                unsupportedGuidedInput = state.unsupportedGuidedInput
                            )
                        }
                        DesignerPhase.FAILED -> DesignerRetry { launchAction { session.check() } }
                        DesignerPhase.UNAVAILABLE -> Text(
                            stringResource(R.string.designer_unavailable)
                        )
                    }
                }
                if (state.phase == DesignerPhase.READY) {
                    DesignerFooter(state.candidate, description.isNotBlank(), use) {
                        generate(description)
                    }
                }
            }
        }
    }
}

@Composable
private fun DesignerRetry(retry: () -> Unit) {
    Text(stringResource(R.string.designer_failed))
    TextButton(onClick = retry) { Text(stringResource(R.string.designer_retry)) }
}

@Composable
private fun DesignerModelSetup(dismiss: () -> Unit, download: () -> Unit) {
    val context = LocalContext.current
    var wifiRequired by remember { mutableStateOf(false) }
    DesignerProvisioning(wifiRequired, dismiss) {
        wifiRequired = !onWifi(context)
        if (!wifiRequired) download()
    }
}

@Composable
private fun DesignerProvisioning(wifiRequired: Boolean, dismiss: () -> Unit, enable: () -> Unit) {
    Text(
        stringResource(R.string.designer_tagline),
        style = MaterialTheme.typography.headlineSmall
    )
    Text(stringResource(R.string.designer_private))
    Text(stringResource(R.string.designer_download_notice))
    if (wifiRequired) Text(stringResource(R.string.designer_wifi_required))
    Button(onClick = enable, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.designer_enable))
    }
    TextButton(onClick = dismiss) { Text(stringResource(R.string.designer_later)) }
}

private fun onWifi(context: Context): Boolean {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
    return manager.getNetworkCapabilities(manager.activeNetwork)
        ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
}
