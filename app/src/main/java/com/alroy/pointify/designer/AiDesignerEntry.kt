package com.alroy.pointify.designer

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alroy.pointify.R
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

internal val LocalDesignerForeground = staticCompositionLocalOf { true }
internal val LocalExpertRasterBackend = staticCompositionLocalOf<ExpertRasterBackend?> { null }

/** Keep the dialog mounted across a stop; release the Nano provider while it is not in use. */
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
    val dialog = remember { DesignerDialogState() }
    val inputChoices = rememberSaveableStateHolder()
    val expertBackend = LocalExpertRasterBackend.current
    val expert = remember(expertBackend) { ExpertRasterSession(expertBackend) }
    var session by remember { mutableStateOf<DesignerSession?>(null) }
    LaunchedEffect(started) {
        if (!started) return@LaunchedEffect
        val next = DesignerSession(createProvider())
        try {
            // Resolve availability before enabling the tool, not before measuring it.
            next.check()
            if (next.state.value.phase == DesignerPhase.UNAVAILABLE) {
                session = null
                return@LaunchedEffect
            }
            next.restorePreview(session?.state?.value)
            session = next
            awaitCancellation()
        } finally {
            next.close()
        }
    }
    inputChoices.SaveableStateProvider("designer-entry") {
        CompositionLocalProvider(LocalDesignerForeground provides started) {
            DesignerLauncher(
                session,
                expert,
                images,
                enabled && (started || provisioning),
                dialog,
                edit
            )
        }
    }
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
internal fun BasicDesignerContent(
    session: DesignerSession,
    state: DesignerState,
    images: LocalImages,
    enabled: Boolean,
    edit: (PointerDesign) -> Unit,
    dismiss: () -> Unit,
    openExpert: (() -> Unit)?,
    inputPicker: @Composable () -> Unit
) {
    val localPrompt = rememberSaveable { mutableStateOf("") }
    val sharedPrompt = LocalDesignerPrompt.current.takeUnless { session.guided }
    var description by (sharedPrompt ?: localPrompt)
    val scope = rememberCoroutineScope()
    var generation by remember { mutableStateOf<Job?>(null) }
    val foreground = LocalDesignerForeground.current
    LaunchedEffect(foreground) {
        if (!foreground) generation?.cancel()
    }
    DesignerSheet(
        session = session,
        state = state,
        images = images,
        description = description,
        changeDescription = {
            if (description != it) {
                session.clearCandidate()
            }
            description = it
        },
        clear = {
            description = ""
            session.clearCandidate()
        },
        launchAction = { action -> scope.launch { action() } },
        generate = { text ->
            if (foreground && generation?.isActive != true) {
                generation = scope.launch { session.generate(text) }
            }
        },
        openExpert = openExpert,
        inputPicker = inputPicker,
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
    inputPicker: @Composable () -> Unit,
    dismiss: () -> Unit,
    use: (PointerDesign) -> Unit
) {
    val fields = rememberSaveableStateHolder()
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
            .padding(12.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 640.dp)
                .fillMaxWidth()
                .height(maxHeight.coerceAtMost(720.dp))
                .imePadding()
                .testTag("designer-basic-sheet"),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column {
                DesignerHeader(dismiss)
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(
                        rememberScrollState()
                    )
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    openExpert?.let { DesignerExpert(it) }
                    inputPicker()
                    when (state.phase) {
                        DesignerPhase.DOWNLOAD_REQUIRED ->
                            DesignerModelSetup(dismiss) { launchAction { session.download() } }
                        DesignerPhase.DOWNLOADING ->
                            DesignerProgress(state, dismiss) { launchAction { session.check() } }
                        DesignerPhase.CHECKING,
                        DesignerPhase.READY,
                        DesignerPhase.GENERATING,
                        DesignerPhase.FAILED -> fields.SaveableStateProvider(
                            "designer-fields"
                        ) {
                            if (state.phase == DesignerPhase.FAILED) {
                                DesignerRetry { launchAction { session.check() } }
                            }
                            PromptWithFeedback(
                                session,
                                state,
                                images,
                                description,
                                changeDescription,
                                clear
                            )
                        }
                        DesignerPhase.UNAVAILABLE -> Text(
                            stringResource(R.string.designer_unavailable)
                        )
                    }
                }
                BasicDesignActions(state, description, use, generate)
            }
        }
    }
}

@Composable
private fun PromptWithFeedback(
    session: DesignerSession,
    state: DesignerState,
    images: LocalImages,
    description: String,
    changeDescription: (String) -> Unit,
    clear: () -> Unit
) {
    val words = remember(session, description) { session.inspectWords(description) }
    DesignerPrompt(
        state.candidate,
        images,
        description,
        changeDescription,
        clear,
        guided = session.guided,
        noCandidate = state.noCandidate,
        words = words,
        enabled = state.phase != DesignerPhase.GENERATING
    )
}

@Composable
private fun BasicDesignActions(
    state: DesignerState,
    description: String,
    use: (PointerDesign) -> Unit,
    generate: (String) -> Unit
) {
    val generating = state.phase == DesignerPhase.GENERATING
    if (state.phase == DesignerPhase.READY || generating) {
        DesignerFooter(state.candidate, description.isNotBlank(), use, generating = generating) {
            generate(description)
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
