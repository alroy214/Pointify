package com.alroy.pointify

import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import com.alroy.pointify.core.CursorMotionMode
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.engine.ActivePointerAnimationService
import com.alroy.pointify.engine.PointerEngine
import com.alroy.pointify.engine.PointerRequests
import com.alroy.pointify.engine.readAvailability
import com.alroy.pointify.engine.stillImagePointerFrames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Start animation through the same native engine as normal Apply. */
internal class ActiveStillPointerController(
    private val activity: ComponentActivity,
    private val model: StudioViewModel
) {
    suspend fun start(request: PointerRequest, selected: () -> Boolean): Boolean =
        start(request, CursorMotionMode.AlsoAtRest, selected)

    suspend fun start(
        request: PointerRequest,
        motionMode: CursorMotionMode,
        selected: () -> Boolean,
    ): Boolean {
        if (motionMode == CursorMotionMode.Off) return false
        val engine = model.engine
        fun canStart() = selected() &&
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        if (!engine.canStartActiveAnimation(::canStart)) return false
        val session = buildSession(request, engine, motionMode)
        return session != null && requestPlayback(session, ::canStart)
    }

    private suspend fun buildSession(
        request: PointerRequest,
        engine: PointerEngine,
        motionMode: CursorMotionMode,
    ) =
        withContext(Dispatchers.Default) {
            val id = request.design.imageId
            val image = model.images.get(id)
            if (id != null && image == null) return@withContext null
            try {
                val clip = stillImagePointerFrames(request, image)
                val microImage = model.images.microPointerImage(request.design)
                PointerRequests.GifSession(
                    clip,
                    request,
                    engine,
                    continuous = true,
                    privateMicroImage = microImage,
                    motionMode = motionMode
                )
            } finally {
                image?.recycle()
            }
        }

    private suspend fun requestPlayback(
        session: PointerRequests.GifSession,
        canStart: () -> Boolean
    ): Boolean {
        var requested = false
        try {
            if (canStart() && PointerRequests.gifRequests.begin(session, model.store)) {
                currentCoroutineContext().ensureActive()
                requested = canStart() && ActivePointerAnimationService.request(activity, session)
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

    suspend fun startIfApplied(key: Any, selected: (PointerRequest) -> CursorMotionMode) {
        val request = model.store.states.first().lastPointerRequest ?: return
        if (animationKey(request.design) != key) return
        val desired = selected(request)
        val current = PointerRequests.gifRequests.state.value
        if (current?.continuous == true && animationKey(current.request.design) == key) {
            if (current.motionMode == desired) return
            PointerRequests.gifRequests.end(current, model.store, model.images)
        }
        start(request, desired) { selected(request) == desired }
    }

    suspend fun stop(key: Any) {
        val session = PointerRequests.gifRequests.state.value ?: return
        if (session.continuous && animationKey(session.request.design) == key) {
            PointerRequests.gifRequests.end(session, model.store, model.images)
        }
    }
}

/** Enabler availability performs IPC; check it on the same dispatcher used by Apply. */
internal suspend fun PointerEngine.canStartActiveAnimation(eligible: () -> Boolean): Boolean =
    eligible() && readAvailability() && eligible()
