package com.alroy.pointify

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.recoverOperation
import com.alroy.pointify.engine.EngineResult
import com.alroy.pointify.engine.PointerEngine
import com.alroy.pointify.engine.PointerRequests
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Resolve user-facing text at the presentation boundary. */
internal data class PointerFeedback(@StringRes val resource: Int, val detail: String? = null) {
    fun resolve(context: Context): String = context.getString(resource)
}

/**
 * Coordinates native requests for one visible studio session. Does not own an
 * Activity, navigation, editor state or persistence implementation. The caller
 * cancels the temporary preview on exit/stop; PointerRequests owns rollback.
 */
internal class StudioPointerActions(
    private val scope: CoroutineScope,
    private val store: StudioStore,
    private val images: LocalImages,
    private val engine: PointerEngine,
    private val onBusy: (Boolean) -> Unit,
    private val onMessage: (PointerFeedback) -> Unit,
    private val onError: (PointerFeedback?) -> Unit
) {
    private var previewJob by mutableStateOf<Job?>(null)
    var previewSeconds by mutableIntStateOf(0)
        private set
    val isPreviewing: Boolean
        get() = previewJob != null

    fun cancelPreview() {
        previewJob?.cancel()
    }

    fun apply(
        request: PointerRequest,
        profileId: String?,
        animate: (suspend (PointerRequest) -> Boolean)? = null,
        onApplied: () -> Unit
    ) {
        var feedback = R.string.status_pointer_sent
        submit(R.string.error_apply_pointer, R.string.status_pointer_sent, onApplied, {
            feedback
        }) {
            val result = PointerRequests.apply(request, store, images, engine, profileId)
            if (result == EngineResult.Submitted && animate != null) {
                var started = false
                recoverOperation(onFailure = {}) { started = animate(request) }
                feedback = if (started) {
                    R.string.status_pointer_animation_requested
                } else {
                    R.string.status_pointer_animation_static
                }
            }
            result
        }
    }

    fun restore() {
        submit(R.string.error_restore_pointer, R.string.status_system_default, {}) {
            PointerRequests.restore(store, engine)
        }
    }

    private fun submit(
        @StringRes errorResource: Int,
        @StringRes successResource: Int,
        onSuccess: () -> Unit,
        successOverride: (() -> Int)? = null,
        request: suspend () -> EngineResult
    ) {
        onBusy(true)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                recoverOperation(onFailure = { error ->
                    onError(
                        PointerFeedback(errorResource, error.message ?: error.javaClass.simpleName)
                    )
                }) {
                    coroutineContext.ensureActive()
                    when (val result = request()) {
                        EngineResult.Submitted -> {
                            onSuccess()
                            onError(null)
                            onMessage(PointerFeedback(successOverride?.invoke() ?: successResource))
                        }
                        is EngineResult.Failed -> onError(
                            PointerFeedback(errorResource, result.reason)
                        )
                    }
                }
            } finally {
                onBusy(false)
            }
        }
    }

    fun preview(request: PointerRequest) {
        onBusy(true)
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var rollbackFailed = false
            try {
                recoverOperation(onFailure = { error ->
                    if (!rollbackFailed) {
                        onError(
                            PointerFeedback(
                                R.string.error_preview_pointer,
                                error.message ?: error.javaClass.simpleName
                            )
                        )
                    }
                }) {
                    coroutineContext.ensureActive()
                    val result = PointerRequests.preview(
                        request,
                        store,
                        images,
                        engine,
                        onTick = { previewSeconds = it },
                        onRollback = { rollback ->
                            if (rollback is EngineResult.Failed) {
                                rollbackFailed = true
                                onError(
                                    PointerFeedback(
                                        R.string.error_rollback_pointer,
                                        rollback.reason
                                    )
                                )
                                onMessage(PointerFeedback(R.string.status_preview_rollback_failed))
                            }
                        }
                    )
                    if (!rollbackFailed) {
                        when (result) {
                            EngineResult.Submitted -> onError(null)
                            is EngineResult.Failed -> onError(
                                PointerFeedback(R.string.error_preview_pointer, result.reason)
                            )
                        }
                    }
                }
            } finally {
                previewSeconds = 0
                previewJob = null
                onBusy(false)
            }
        }
        previewJob = job.takeUnless { it.isCompleted }
    }
}
