package com.alroy.pointify.designer

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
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
import com.alroy.pointify.StillImageCursorControls
import com.alroy.pointify.StudioCursorMotionPreviews
import com.alroy.pointify.core.CursorMotionMode
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val CENTER_HOTSPOT = .5f

private data class ExpertEditorState(
    val draft: ExpertRasterDraft? = null,
    val generating: Boolean = false,
    val failed: Boolean = false,
    val unsupported: Boolean = false,
    val motionMode: CursorMotionMode = CursorMotionMode.Off
)

@Composable
internal fun ExpertDesignerContent(
    session: ExpertRasterSession,
    images: LocalImages,
    enabled: Boolean,
    edit: (PointerDesign) -> Unit,
    dismiss: () -> Unit,
    switchToBasic: (() -> Unit)?
) {
    var description by rememberExpertPrompt(session)
    var state by remember(session) { mutableStateOf(ExpertEditorState()) }
    val inspection = rememberExpertVocabulary(session, description)
    val accepted = !session.validatesVocabulary || inspection?.modelPrompt != null
    val scope = rememberCoroutineScope()
    var generation by remember(session) { mutableStateOf<Job?>(null) }
    val foreground = LocalDesignerForeground.current
    LaunchedEffect(foreground) {
        if (!foreground) generation?.cancel()
    }
    val cursorMotion = LocalStillImageCursorControls.current
    val rememberPublication = LocalRememberExpertEditorPublication.current
    val adoptSaved = LocalAdoptSavedExpertDesign.current
    val publicationState = LocalExpertDraftPublication.current
    val publication = state.draft?.let { publicationState?.invoke(it) }
    val adoption =
        ExpertDraftUse(images, cursorMotion, adoptSaved, edit, dismiss, rememberPublication)
    ExpertDesignerSheet(
        state,
        publication,
        description,
        {
            if (description != it) {
                state = state.copy(draft = null, failed = false, unsupported = false)
            }
            description = it
        },
        switchToBasic,
        changeMotion = { state = state.copy(motionMode = it) },
        generate = {
            if (foreground && accepted && !state.generating) {
                val previous = state
                val prompt = description
                state = previous.copy(generating = true, failed = false, unsupported = false)
                generation = scope.launch {
                    try {
                        state = generateExpertDraft(session, prompt, previous)
                    } catch (cancelled: CancellationException) {
                        state = previous
                        throw cancelled
                    }
                }
            }
        },
        use = { draft ->
            val latest = publicationState?.invoke(draft)
            if (enabled && !adoption.accept(draft, state.motionMode, latest)) {
                state = state.copy(failed = true)
            }
        },
        dismiss = dismiss,
        setup = LocalExpertLabSetup.current,
        accepted = accepted,
        vocabulary = { inspection?.let { ExpertVocabularyFeedback(it) } },
        inspiration = rememberExpertInspiration(session)
    )
}

private class ExpertDraftUse(
    private val images: LocalImages,
    private val motion: StillImageCursorControls?,
    private val adopt: ((SavedPointer) -> Boolean)?,
    private val edit: (PointerDesign) -> Unit,
    private val dismiss: () -> Unit,
    private val rememberPublication: ((ExpertEditorPublication) -> Unit)?
) {
    fun accept(
        draft: ExpertRasterDraft,
        mode: CursorMotionMode,
        publication: ExpertDraftPublicationUi?
    ): Boolean {
        val saved = publication?.profile
        return when {
            saved != null -> adoptExisting(saved, mode)
            publication?.working == true -> true
            else -> acceptExpertDraft(
                draft,
                images,
                motion,
                mode,
                edit,
                dismiss,
                rememberPublication
            )
        }
    }

    private fun adoptExisting(saved: SavedPointer, mode: CursorMotionMode): Boolean {
        if (adopt?.invoke(saved) != true) return false
        motion?.setMode(saved.design, mode)
        dismiss()
        return true
    }
}

private fun acceptExpertDraft(
    draft: ExpertRasterDraft,
    images: LocalImages,
    controls: StillImageCursorControls?,
    motionMode: CursorMotionMode,
    edit: (PointerDesign) -> Unit,
    dismiss: () -> Unit,
    rememberPublication: ((ExpertEditorPublication) -> Unit)?
): Boolean = try {
    val design = draft.use(images, PointerDesign(), CENTER_HOTSPOT, CENTER_HOTSPOT)
    if (design.imageId != null) controls?.setMode(design, motionMode)
    edit(design)
    val recipe = draft.recipe
    if (recipe != null) {
        val candidate = CommunityExpertRecipe(recipe, false, draft)
        rememberPublication?.invoke(ExpertEditorPublication(design, candidate))
    }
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
    previous: ExpertEditorState
): ExpertEditorState = try {
    val draft = session.generate(prompt)
    previous.copy(draft = draft ?: previous.draft, failed = draft == null, unsupported = false)
} catch (_: UnsupportedExpertPrompt) {
    previous.copy(unsupported = true, failed = false)
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    previous.copy(failed = true, unsupported = false)
}

@Composable
private fun expertDialogInsets(): WindowInsets =
    WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.ime)

@Composable
private fun ExpertDesignerSheet(
    state: ExpertEditorState,
    publication: ExpertDraftPublicationUi?,
    description: String,
    changeDescription: (String) -> Unit,
    switchToBasic: (() -> Unit)?,
    changeMotion: (CursorMotionMode) -> Unit,
    generate: () -> Unit,
    use: (ExpertRasterDraft) -> Unit,
    dismiss: () -> Unit,
    setup: ExpertLabSetup?,
    accepted: Boolean,
    vocabulary: @Composable () -> Unit,
    inspiration: ExpertInspiration
) {
    val interactive = LocalDesignerForeground.current && !state.generating
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .windowInsetsPadding(expertDialogInsets())
            .padding(12.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth()
                .height(maxHeight.coerceAtMost(720.dp))
                .testTag("designer-expert-sheet"),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column {
                DesignerHeader(dismiss)
                Column(
                    Modifier.weight(1f).fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    DesignerExpert(switchToBasic.takeIf { interactive }, checked = true)
                    DesignerPromptField(
                        description,
                        changeDescription,
                        enabled = interactive,
                        tag = "designer-expert-prompt"
                    )
                    vocabulary()
                    state.draft?.let { draft ->
                        ExpertPreview(draft, state.motionMode, changeMotion)
                        ExpertCommunityReviewButton(
                            draft,
                            animated = false,
                            dismiss = dismiss,
                            publication = publication
                        )
                    }
                    ExpertInspirationSection(
                        description,
                        changeDescription,
                        interactive,
                        inspiration
                    )
                    setup?.content?.invoke()
                    ExpertFailureText(state)
                }
                ExpertFooter(
                    state,
                    interactive && accepted && description.isNotBlank() && setup?.ready != false,
                    generate,
                    use,
                    canUse = publication?.let { !it.working || it.profile != null } ?: true
                )
            }
        }
    }
}

@Composable
private fun ExpertInspirationSection(
    description: String,
    changeDescription: (String) -> Unit,
    interactive: Boolean,
    inspiration: ExpertInspiration
) {
    DesignerSuggestionChips(
        description,
        changeDescription,
        interactive,
        inspiration.suggestions
    )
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
private fun ExpertPreview(
    draft: ExpertRasterDraft,
    motionMode: CursorMotionMode,
    changeMotion: (CursorMotionMode) -> Unit
) {
    val bitmap = remember(draft) {
        val bytes = draft.previewBytes()
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }
    if (bitmap != null) {
        StudioCursorMotionPreviews(
            designKey = draft,
            selected = motionMode,
            onSelected = changeMotion,
            appliesToCursor = LocalStillImageCursorControls.current != null,
            hotspotX = CENTER_HOTSPOT,
            hotspotY = CENTER_HOTSPOT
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
    use: (ExpertRasterDraft) -> Unit,
    canUse: Boolean
) {
    val draft = state.draft.takeIf { canUse }
    DesignerFooter(
        candidate = draft,
        canGenerate = hasDescription && !state.generating,
        use = use,
        generating = state.generating,
        generate = generate
    )
}
