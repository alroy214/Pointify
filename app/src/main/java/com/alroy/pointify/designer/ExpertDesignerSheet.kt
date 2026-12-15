package com.alroy.pointify.designer

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.LocalStillImageCursorControls
import com.alroy.pointify.R
import com.alroy.pointify.StillImageAnimation
import com.alroy.pointify.StillImageCursorControls
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val CENTER_HOTSPOT = .5f

private data class ExpertEditorState(
    val draft: ExpertRasterDraft? = null,
    val generating: Boolean = false,
    val failed: Boolean = false,
    val unsupported: Boolean = false,
    val animate: Boolean = false
)

@Composable
internal fun ExpertDesignerContent(
    session: ExpertRasterSession,
    images: LocalImages,
    enabled: Boolean,
    edit: (PointerDesign) -> Unit,
    dismiss: () -> Unit,
    switchToBasic: (() -> Unit)?,
    captionSession: DesignerSession? = null,
    captionFirst: Boolean = false,
    inputPicker: @Composable () -> Unit = {}
) {
    var description by rememberExpertPrompt(session)
    var state by remember(session) { mutableStateOf(ExpertEditorState()) }
    var approvedCaption by remember(session, captionSession) { mutableStateOf<String?>(null) }
    var captionRequested by remember(session, captionSession) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val setup = LocalExpertLabSetup.current
    val cursorMotion = LocalStillImageCursorControls.current
    ExpertDesignerSheet(
        state,
        description,
        {
            if (description != it) {
                state = state.copy(unsupported = false)
                approvedCaption = null
                captionRequested = false
            }
            description = it
        },
        switchToBasic,
        toggleMotion = { state = state.copy(animate = it) },
        generate = {
            if (captionFirst && captionSession != null && approvedCaption != description) {
                captionRequested = true
            } else if (!state.generating) {
                val previous = state.draft
                state = ExpertEditorState(generating = true)
                val prompt = description
                scope.launch { state = generateExpertDraft(session, prompt, previous) }
            }
        },
        use = { draft ->
            if (enabled) {
                val applied =
                    acceptExpertDraft(draft, images, cursorMotion, state.animate, edit, dismiss)
                if (!applied) state = state.copy(failed = true)
            }
        },
        dismiss = dismiss,
        setup = setup,
        inputPicker = inputPicker,
        captionHelp = {
            if ((state.unsupported || captionRequested) && captionSession != null) {
                key(captionSession, description, captionRequested) {
                    ExpertCaptionHelp(
                        captionSession,
                        description,
                        autoSuggest = captionRequested
                    ) { caption ->
                        approvedCaption = caption
                        captionRequested = false
                        state = state.copy(unsupported = false)
                        description = caption
                    }
                }
            }
        }
    )
}

private fun acceptExpertDraft(
    draft: ExpertRasterDraft,
    images: LocalImages,
    controls: StillImageCursorControls?,
    animate: Boolean,
    edit: (PointerDesign) -> Unit,
    dismiss: () -> Unit
): Boolean = try {
    val design = draft.use(images, PointerDesign(), CENTER_HOTSPOT, CENTER_HOTSPOT)
    design.imageId?.let { controls?.setSelected(it, animate) }
    edit(design)
    dismiss()
    true
} catch (_: Exception) {
    false
}

@Composable
private fun rememberExpertPrompt(session: ExpertRasterSession): MutableState<String> {
    val fallback = remember(session) { mutableStateOf("") }
    return LocalDesignerPrompt.current ?: fallback
}

private suspend fun generateExpertDraft(
    session: ExpertRasterSession,
    prompt: String,
    previous: ExpertRasterDraft?
): ExpertEditorState = try {
    val draft = session.generate(prompt)
    ExpertEditorState(draft = draft, failed = draft == null)
} catch (_: UnsupportedExpertPrompt) {
    ExpertEditorState(draft = previous, unsupported = true)
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    ExpertEditorState(failed = true)
}

@Composable
private fun ExpertDesignerSheet(
    state: ExpertEditorState,
    description: String,
    changeDescription: (String) -> Unit,
    switchToBasic: (() -> Unit)?,
    toggleMotion: (Boolean) -> Unit,
    generate: () -> Unit,
    use: (ExpertRasterDraft) -> Unit,
    dismiss: () -> Unit,
    setup: ExpertLabSetup?,
    inputPicker: @Composable () -> Unit,
    captionHelp: @Composable () -> Unit
) {
    BoxWithConstraints(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(12.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().heightIn(max = maxHeight),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column {
                DesignerHeader(dismiss)
                Column(
                    Modifier.weight(1f, fill = false).fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    DesignerExpert(switchToBasic.takeUnless { state.generating }, checked = true)
                    inputPicker()
                    DesignerPromptField(
                        description,
                        changeDescription,
                        enabled = !state.generating,
                        tag = "designer-expert-prompt"
                    )
                    state.draft?.let { draft ->
                        ExpertPreview(draft, state.animate, toggleMotion)
                        ExpertCommunityReviewButton(draft, animated = false, dismiss = dismiss)
                    }
                    DesignerSuggestions(description, changeDescription, enabled = !state.generating)
                    setup?.content?.invoke()
                    ExpertFailureText(state)
                    captionHelp()
                    if (state.generating) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                ExpertFooter(
                    state,
                    description.isNotBlank() && setup?.ready != false,
                    generate,
                    use
                )
            }
        }
    }
}

@Composable
private fun ExpertFailureText(state: ExpertEditorState) {
    when {
        state.unsupported -> Text(
            stringResource(R.string.designer_expert_sprite_words),
            Modifier.testTag("designer-expert-unsupported")
        )
        state.failed -> Text(stringResource(R.string.designer_failed))
    }
}

@Composable
private fun ExpertPreview(draft: ExpertRasterDraft, animate: Boolean, toggle: (Boolean) -> Unit) {
    val bitmap = remember(draft) {
        val bytes = draft.previewBytes()
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }
    if (bitmap != null) {
        StillImageAnimation(
            draft,
            checked = animate,
            onCheckedChange = toggle,
            appliesToCursor = LocalStillImageCursorControls.current != null
        ) { motion ->
            Image(
                bitmap,
                stringResource(R.string.designer_candidate),
                Modifier.size(112.dp).testTag("designer-expert-preview").then(motion)
            )
        }
    }
}

@Composable
private fun ExpertFooter(
    state: ExpertEditorState,
    hasDescription: Boolean,
    generate: () -> Unit,
    use: (ExpertRasterDraft) -> Unit
) {
    val draft = state.draft
    DesignerFooter(
        candidate = draft,
        canGenerate = hasDescription && !state.generating,
        use = use,
        generate = generate
    )
}
