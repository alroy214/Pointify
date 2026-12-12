package com.alroy.pointify

import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.designer.ExpertGifActions
import com.alroy.pointify.designer.ExpertGifPreview
import com.alroy.pointify.designer.POINTIFY_EXPERT_MOUNTED
import com.alroy.pointify.engine.AdaptiveScalingService
import com.alroy.pointify.engine.CursorGif
import com.alroy.pointify.engine.PointerRequests
import com.alroy.pointify.engine.SamsungEngine
import com.alroy.pointify.engine.ScalingStartResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Foreground request only. The existing session owns playback and rollback. */
internal class GifTrialController(private val activity: ComponentActivity) {
    private fun isPrivateLab(): Boolean =
        POINTIFY_EXPERT_MOUNTED && activity.packageName == "com.alroy.pointify.preview.expertlab"

    private fun isExpertPreview(): Boolean = POINTIFY_EXPERT_MOUNTED &&
        (activity.packageName == "com.alroy.pointify.preview" || isPrivateLab())

    fun available(): Boolean =
        (activity.packageName == "com.alroy.pointify.preview" || isPrivateLab()) &&
            AdaptiveScalingService.isSupported()

    fun expertActions(model: StudioViewModel): ExpertGifActions? {
        if (!isExpertPreview()) return null
        val trial: (suspend (ExpertGifPreview) -> Boolean)? = if (available()) {
            { animation -> startExpert(animation, model) }
        } else {
            null
        }
        return ExpertGifActions(trial)
    }

    private suspend fun startExpert(animated: ExpertGifPreview, model: StudioViewModel): Boolean {
        if (!expertForeground()) return false
        val state = model.store.states.first()
        currentCoroutineContext().ensureActive()
        val design = animated.withHotspot(state.draft)
        val request = PointerRequest(design, activity.resources.displayMetrics.density)
        return begin(animated.clip, request, model, ::expertForeground)
    }

    suspend fun startImported(bytes: ByteArray, model: StudioViewModel): Boolean {
        if (!importForeground()) return false
        val clip = withContext(Dispatchers.IO) { CursorGif.decode(bytes.inputStream()) }
        val state = model.store.states.first()
        val request = PointerRequest(state.draft, activity.resources.displayMetrics.density)
        return begin(clip, request, model, ::importForeground)
    }

    private fun importForeground(): Boolean =
        available() && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    private fun expertForeground(): Boolean = isExpertPreview() && available() &&
        activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    suspend fun begin(
        clip: CursorGif.Clip,
        request: PointerRequest,
        model: StudioViewModel,
        canStart: () -> Boolean
    ): Boolean {
        if (!canStart()) return false
        val session = PointerRequests.GifSession(clip, request, SamsungEngine())
        var requested = false
        try {
            if (PointerRequests.gifRequests.begin(session)) {
                currentCoroutineContext().ensureActive()
                requested = canStart() &&
                    AdaptiveScalingService.startGif(activity) == ScalingStartResult.REQUESTED
            }
            return requested
        } finally {
            if (!requested) {
                withContext(NonCancellable) {
                    PointerRequests.gifRequests.end(session, model.store, model.images)
                }
            }
        }
    }
}
