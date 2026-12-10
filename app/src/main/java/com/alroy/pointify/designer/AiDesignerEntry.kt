package com.alroy.pointify.designer

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alroy.pointify.ActionGlyph
import com.alroy.pointify.EditorSecondaryButton
import com.alroy.pointify.R
import com.alroy.pointify.StudioDimensions
import com.alroy.pointify.StudioGlyph
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

/** Session exists only while the editor is visible and started. */
@Composable
internal fun AiDesignerEntry(images: LocalImages, enabled: Boolean, edit: (PointerDesign) -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    if (!lifecycleState.isAtLeast(Lifecycle.State.STARTED)) return
    var session by remember { mutableStateOf<DesignerSession?>(null) }
    LaunchedEffect(Unit) {
        val provider = createProvider() ?: return@LaunchedEffect
        val next = DesignerSession(provider)
        try {
            session = next
            next.check()
            awaitCancellation()
        } finally {
            session = null
            next.close()
        }
    }
    session?.let { DesignerLauncher(it, images, enabled, edit) }
}

private fun createProvider(): DesignerProvider? = try {
    NanoDesignerProvider()
} catch (_: Exception) {
    null
} catch (_: LinkageError) {
    null
}

@Composable
private fun DesignerLauncher(
    session: DesignerSession,
    images: LocalImages,
    enabled: Boolean,
    edit: (PointerDesign) -> Unit
) {
    val state by session.state.collectAsState()
    var open by remember { mutableStateOf(false) }
    var description by rememberSaveable { mutableStateOf("") }
    var expert by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var generation by remember { mutableStateOf<Job?>(null) }
    val dismiss = {
        generation?.cancel()
        open = false
    }
    if (state.phase == DesignerPhase.UNAVAILABLE) return
    EditorSecondaryButton(onClick = { open = true }, enabled = enabled) {
        ActionGlyph(StudioGlyph.Sparkles)
        Spacer(Modifier.width(StudioDimensions.CompactIconGap))
        Text(stringResource(R.string.designer_action))
    }
    if (open) {
        Dialog(
            onDismissRequest = dismiss,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false
            )
        ) {
            DesignerSheet(
                session = session,
                state = state,
                images = images,
                description = description,
                changeDescription = { description = it },
                clear = {
                    description = ""
                    session.clearCandidate()
                },
                expert = expert,
                changeExpert = { expert = it },
                launchAction = { action -> scope.launch { action() } },
                generate = { text, creative ->
                    if (generation?.isActive != true) {
                        generation = scope.launch { session.generate(text, creative) }
                    }
                },
                dismiss = dismiss,
                use = {
                    if (enabled) {
                        edit(it)
                        session.clearCandidate()
                        open = false
                    }
                }
            )
        }
    }
}

@Composable
private fun DesignerSheet(
    session: DesignerSession,
    state: DesignerState,
    images: LocalImages,
    description: String,
    changeDescription: (String) -> Unit,
    clear: () -> Unit,
    expert: Boolean,
    changeExpert: (Boolean) -> Unit,
    launchAction: (suspend () -> Unit) -> Unit,
    generate: (String, Boolean) -> Unit,
    dismiss: () -> Unit,
    use: (PointerDesign) -> Unit
) {
    val context = LocalContext.current
    var wifiRequired by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxWidth().fillMaxHeight().safeDrawingPadding().imePadding().padding(12.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().fillMaxHeight(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column {
                DesignerHeader(dismiss)
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when (state.phase) {
                        DesignerPhase.DOWNLOAD_REQUIRED -> {
                            DesignerProvisioning(wifiRequired, dismiss) {
                                wifiRequired = !onWifi(context)
                                if (!wifiRequired) launchAction { session.download() }
                            }
                        }
                        DesignerPhase.DOWNLOADING,
                        DesignerPhase.GENERATING,
                        DesignerPhase.CHECKING -> {
                            DesignerProgress(state, dismiss) { launchAction { session.check() } }
                        }
                        DesignerPhase.READY -> {
                            DesignerPrompt(
                                state.candidate,
                                images,
                                description,
                                changeDescription,
                                clear,
                                expert,
                                changeExpert
                            )
                        }
                        DesignerPhase.FAILED -> {
                            DesignerRetry { launchAction { session.check() } }
                        }
                        DesignerPhase.UNAVAILABLE -> Text(
                            stringResource(R.string.designer_unavailable)
                        )
                    }
                }
                if (state.phase == DesignerPhase.READY) {
                    DesignerFooter(state.candidate, description.isNotBlank(), use) {
                        generate(description, expert)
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
