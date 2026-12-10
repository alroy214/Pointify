package com.alroy.pointify.designer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.alroy.pointify.EditorToolButton
import com.alroy.pointify.R
import com.alroy.pointify.StudioGlyph
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import kotlinx.coroutines.awaitCancellation

private data class BasicInputState(
    val active: DesignerSession?,
    val nano: DesignerSession?,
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
    val guided = if (nano == null) session?.takeIf { it.guided } else rememberGuidedSession(open)
    val options = listOfNotNull(
        DesignerInput.NANO.takeIf { nano != null },
        DesignerInput.GUIDED.takeIf { guided != null }
    )
    val nanoReady =
        nano != null && (phase == DesignerPhase.READY || phase == DesignerPhase.GENERATING)
    val selected = selectDesignerInput(options, choice, nanoReady)
    val active = if (selected == DesignerInput.NANO) nano else guided
    return BasicInputState(active, nano, nanoReady, options, selected, available)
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
            if (expert.available && (expertMode || !basic.available)) {
                ExpertRoute(
                    expert, images, enabled, edit, dismiss, basic, expertChoice,
                    { expertChoice = it }, { expertMode = false }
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
                    { expertMode = true }
                )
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
    val options = listOfNotNull(DesignerInput.NANO.takeIf { basic.nanoReady }, DesignerInput.DIRECT)
    val selected = selectDesignerInput(options, choice, basic.nanoReady)
    val useNano = selected == DesignerInput.NANO
    key(expert) {
        ExpertDesignerContent(
            expert, images, enabled, edit, dismiss,
            openBasic.takeIf { basic.available },
            nanoSession = basic.nano.takeIf { useNano },
            nanoFirst = useNano,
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
internal fun DesignerActionButton(enabled: Boolean, open: () -> Unit) {
    EditorToolButton(
        label = stringResource(R.string.designer_action),
        glyph = StudioGlyph.Sparkles,
        enabled = enabled,
        onClick = open,
        accent = true
    )
}
