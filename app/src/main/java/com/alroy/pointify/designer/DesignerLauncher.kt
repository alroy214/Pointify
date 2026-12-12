package com.alroy.pointify.designer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.alroy.pointify.EditorToolButton
import com.alroy.pointify.R
import com.alroy.pointify.StudioGlyph
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import kotlinx.coroutines.awaitCancellation

internal val LocalDesignerPrompt = staticCompositionLocalOf<MutableState<String>?> { null }

private data class BasicInputState(
    val active: DesignerSession?,
    val nano: DesignerSession?,
    val localText: DesignerSession?,
    val nanoReady: Boolean,
    val options: List<DesignerInput>,
    val selected: DesignerInput?,
    val available: Boolean
)

@Composable
private fun resolveBasicInputs(
    session: DesignerSession?,
    open: Boolean,
    choice: DesignerInput?
): BasicInputState {
    val phase = session?.state?.collectAsState()?.value?.phase ?: DesignerPhase.UNAVAILABLE
    val available = session != null && phase != DesignerPhase.UNAVAILABLE
    val nano = session?.takeIf { !it.guided && available }
    val text = rememberFreeTextSession(open)
    val guided = if (nano == null) session?.takeIf { it.guided } else rememberGuidedSession(open)
    val options = listOfNotNull(
        DesignerInput.NANO.takeIf { nano != null },
        DesignerInput.FREE_TEXT.takeIf { text != null },
        DesignerInput.GUIDED.takeIf { guided != null }
    )
    val nanoReady =
        nano != null && (phase == DesignerPhase.READY || phase == DesignerPhase.GENERATING)
    val selected = selectDesignerInput(options, choice, nanoReady)
    val active = when (selected) {
        DesignerInput.NANO -> nano
        DesignerInput.FREE_TEXT -> text
        else -> guided
    }
    return BasicInputState(active, nano, text, nanoReady, options, selected, available)
}

@Composable
internal fun DesignerLauncher(
    session: DesignerSession?,
    expert: ExpertRasterSession,
    images: LocalImages,
    enabled: Boolean,
    edit: (PointerDesign) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    var expertMode by remember { mutableStateOf(false) }
    var basicChoice by rememberSaveable { mutableStateOf<DesignerInput?>(null) }
    var expertChoice by rememberSaveable { mutableStateOf<DesignerInput?>(null) }
    val basic = resolveBasicInputs(session, open, basicChoice)
    val dismiss = { open = false }
    val canOpen = basic.available || expert.available
    DesignerActionButton(enabled = enabled && canOpen, open = { open = true })
    if (open && canOpen) {
        Dialog(
            onDismissRequest = dismiss,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false
            )
        ) {
            val sharedPrompt = rememberSaveable { mutableStateOf("") }
            val sharedField = remember {
                movableContentOf<DesignerPromptFieldState> { DesignerPromptFieldBody(it) }
            }
            val focus = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            val switchMode: (Boolean) -> Unit = { useExpert ->
                focus.clearFocus(force = true)
                keyboard?.hide()
                expertMode = useExpert
            }
            CompositionLocalProvider(
                LocalDesignerPrompt provides sharedPrompt,
                LocalDesignerPromptField provides sharedField
            ) {
                if (expert.available && (expertMode || !basic.available)) {
                    ExpertRoute(
                        expert, images, enabled, edit, dismiss, basic, expertChoice,
                        { expertChoice = it }, { switchMode(false) }
                    )
                } else {
                    BasicRoute(
                        basic,
                        images,
                        enabled,
                        edit,
                        dismiss,
                        expert.available,
                        { basicChoice = it },
                        { switchMode(true) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ExpertRoute(
    expert: ExpertRasterSession,
    images: LocalImages,
    enabled: Boolean,
    edit: (PointerDesign) -> Unit,
    dismiss: () -> Unit,
    basic: BasicInputState,
    choice: DesignerInput?,
    choose: (DesignerInput) -> Unit,
    openBasic: () -> Unit
) {
    val options = listOfNotNull(
        DesignerInput.NANO.takeIf { basic.nanoReady },
        DesignerInput.DIRECT,
        DesignerInput.FREE_TEXT.takeIf { basic.localText != null }
    )
    val selected = selectDesignerInput(options, choice, basic.nanoReady)
    val captionSession = when (selected) {
        DesignerInput.NANO -> basic.nano
        DesignerInput.FREE_TEXT -> basic.localText
        else -> null
    }
    key(expert) {
        ExpertDesignerContent(
            expert, images, enabled, edit, dismiss,
            openBasic.takeIf { basic.available },
            captionSession = captionSession,
            captionFirst = captionSession != null,
            inputPicker = { DesignerInputPicker(options, selected, choose) }
        )
    }
}

@Composable
private fun BasicRoute(
    basic: BasicInputState,
    images: LocalImages,
    enabled: Boolean,
    edit: (PointerDesign) -> Unit,
    dismiss: () -> Unit,
    expertAvailable: Boolean,
    choose: (DesignerInput) -> Unit,
    openExpert: () -> Unit
) {
    val session = basic.active ?: return
    val state by session.state.collectAsState()
    key(session) {
        BasicDesignerContent(
            session,
            state,
            images,
            enabled,
            edit,
            dismiss,
            openExpert.takeIf { expertAvailable },
            inputPicker = { DesignerInputPicker(basic.options, basic.selected, choose) }
        )
    }
}

@Composable
private fun rememberGuidedSession(open: Boolean): DesignerSession? {
    var session by remember { mutableStateOf<DesignerSession?>(null) }
    LaunchedEffect(open) {
        if (!open) return@LaunchedEffect
        val next = DesignerSession(GuidedBasicDesignerProvider())
        try {
            next.check()
            session = next
            awaitCancellation()
        } finally {
            session = null
            next.close()
        }
    }
    return session
}

@Composable
private fun rememberFreeTextSession(open: Boolean): DesignerSession? {
    val assets = LocalContext.current.applicationContext.assets
    val provider = remember(assets) { FreeTextDesignerProvider(assets) }
    var session by remember(provider) { mutableStateOf<DesignerSession?>(null) }
    LaunchedEffect(provider, open) {
        if (!open) return@LaunchedEffect
        val next = DesignerSession(provider)
        try {
            next.check()
            if (next.state.value.phase == DesignerPhase.READY) session = next
            awaitCancellation()
        } finally {
            session = null
            next.close()
        }
    }
    return session
}

@Composable
internal fun DesignerActionButton(enabled: Boolean, open: () -> Unit) {
    EditorToolButton(
        label = stringResource(R.string.designer_action),
        glyph = StudioGlyph.Sparkles,
        enabled = enabled,
        onClick = open,
        accent = true
    )
}
