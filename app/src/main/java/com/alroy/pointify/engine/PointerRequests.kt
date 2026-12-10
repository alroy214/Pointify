package com.alroy.pointify.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.recoverOperation
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal object PointerRequests {
    private const val PREVIEW_SECONDS = 5
    private const val SECOND_MS = 1_000L
    private val lock = Mutex()

    @Volatile
    var nativeRevision = 0L
        private set

    // Do not interfere with an Apply, Restore or temporary Preview.
    suspend fun adaptiveSubmit(
        expected: PointerRequest,
        icon: android.view.PointerIcon,
        store: StudioStore,
        engine: PointerEngine
    ): Long? {
        if (!lock.tryLock()) return null
        try {
            return if (store.states.first().lastPointerRequest != expected) {
                null
            } else {
                val result = withContext(engine.requestDispatcher) { engine.apply(icon) }
                when (result) {
                    EngineResult.Submitted -> nativeRevision
                    is EngineResult.Failed -> error(result.reason)
                }
            }
        } finally {
            lock.unlock()
        }
    }

    suspend fun apply(
        request: PointerRequest,
        store: StudioStore,
        images: LocalImages,
        engine: PointerEngine,
        profileId: String? = null
    ) = lock.withLock {
        val icon = renderIcon(request, images)
        coroutineContext.ensureActive()
        // Once submitted, finish the durable record even if the Activity goes away.
        withContext(NonCancellable) {
            withContext(engine.requestDispatcher) { engine.apply(icon) }.also { result ->
                if (result == EngineResult.Submitted) {
                    nativeRevision++
                    store.change { current ->
                        current.copy(
                            lastPointerRequest = request,
                            disabledPointerRequest = null,
                            draft = request.design,
                            savedDraft = request.design,
                            activeProfileId = profileId?.takeIf { id ->
                                current.saved.any { it.id == id }
                            }
                        )
                    }
                }
            }
        }
    }

    suspend fun restore(store: StudioStore, engine: PointerEngine) = lock.withLock {
        coroutineContext.ensureActive()
        withContext(NonCancellable) {
            withContext(engine.requestDispatcher) { engine.restore() }.also { result ->
                if (result == EngineResult.Submitted) {
                    store.change {
                        it.copy(
                            lastPointerRequest = null,
                            disabledPointerRequest =
                            it.lastPointerRequest ?: it.disabledPointerRequest
                        )
                    }
                }
            }
        }
    }

    suspend fun toggle(
        store: StudioStore,
        images: LocalImages,
        engine: PointerEngine
    ): EngineResult = lock.withLock {
        val state = store.states.first()
        val active = state.lastPointerRequest
        val previous = state.disabledPointerRequest
        withContext(NonCancellable) {
            val result = when {
                active != null -> {
                    Log.i("Pointify", "Tile OFF: clearing native default override")
                    withContext(engine.requestDispatcher) { engine.restore() }
                }
                previous != null -> {
                    Log.i("Pointify", "Tile ON: submitting last applied pointer")
                    submit(previous, images, engine)
                }
                else -> EngineResult.Failed("No previously applied pointer")
            }
            if (result == EngineResult.Submitted) {
                nativeRevision++
                store.change {
                    it.copy(
                        lastPointerRequest = if (active == null) previous else null,
                        disabledPointerRequest = active
                    )
                }
            }
            result
        }
    }

    suspend fun factoryReset(store: StudioStore, engine: PointerEngine) = lock.withLock {
        store.change { StudioState() }
        withContext(engine.requestDispatcher) {
            if (engine.available) {
                engine.restore()
            } else {
                EngineResult.Failed(
                    "Native pointer API unavailable."
                )
            }
        }
    }

    suspend fun onBoot(store: StudioStore, images: LocalImages, engine: PointerEngine) =
        lock.withLock {
            val state = store.states.first()
            val request = state.lastPointerRequest
            if (state.remouseOnBoot && request != null) submit(request, images, engine) else null
        }

    /**
     * A temporary native request, never persisted. Hold the same lock used by
     * apply/restore/boot, and restore even when the UI coroutine is cancelled.
     * The previous request is Pointify's last successful submission, not a
     * readback of an arbitrary system or third-party pointer.
     */
    suspend fun preview(
        request: PointerRequest,
        store: StudioStore,
        images: LocalImages,
        engine: PointerEngine,
        onTick: (Int) -> Unit,
        onRollback: (EngineResult) -> Unit
    ): EngineResult = lock.withLock {
        val previous = store.states.first().lastPointerRequest
        // Render the rollback before changing the native pointer. If this fails,
        // do not start a preview that cannot reliably be undone.
        val previousIcon = previous?.let { renderIcon(it, images) }
        val candidateIcon = renderIcon(request, images)
        coroutineContext.ensureActive()
        var attempted = false
        try {
            val result = withContext(engine.requestDispatcher) {
                attempted = true
                engine.apply(candidateIcon)
            }
            if (result == EngineResult.Submitted) {
                for (seconds in PREVIEW_SECONDS downTo 1) {
                    onTick(seconds)
                    delay(SECOND_MS)
                }
            }
            result
        } finally {
            if (attempted) {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    val result = withContext(engine.requestDispatcher) {
                        recoverOperation(
                            propagateCancellation = false,
                            onFailure = { error ->
                                EngineResult.Failed(error.message ?: error.javaClass.simpleName)
                            }
                        ) {
                            if (previousIcon == null) {
                                engine.restore()
                            } else {
                                engine.apply(previousIcon)
                            }
                        }
                    }
                    nativeRevision++
                    onRollback(result)
                }
            }
        }
    }

    suspend fun renderIcon(request: PointerRequest, images: LocalImages) =
        withContext(Dispatchers.IO) {
            val image = images.get(request.design.imageId)
            try {
                PointerRenderer.render(request.design, request.density, image).icon()
            } finally {
                image?.recycle()
            }
        }

    private suspend fun submit(
        request: PointerRequest,
        images: LocalImages,
        engine: PointerEngine
    ): EngineResult {
        val rendered = withContext(Dispatchers.IO) {
            val image = images.get(request.design.imageId)
            try {
                PointerRenderer.render(request.design, request.density, image)
            } finally {
                image?.recycle()
            }
        }
        Log.i(
            "Pointify",
            "Submitting native pointer globally: density=${request.density}, " +
                "bitmap=${rendered.bitmap.width}x${rendered.bitmap.height}, " +
                "hotspot=${rendered.x},${rendered.y}"
        )
        return withContext(engine.requestDispatcher) { engine.apply(rendered.icon()) }
    }
}

class RemouseOnBootReceiver : BroadcastReceiver() {
    private companion object {
        const val BOOT_TIMEOUT_MS = 8_000L
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                recoverOperation<Unit>(propagateCancellation = false, onFailure = { error ->
                    Log.w(
                        "Pointify",
                        "Could not reapply pointer after boot: ${error.javaClass.simpleName}"
                    )
                }) {
                    val result = withTimeout(BOOT_TIMEOUT_MS) {
                        PointerRequests.onBoot(StudioStore(app), LocalImages(app), SamsungEngine())
                    }
                    if (result == EngineResult.Submitted) {
                        AdaptiveScalingService.startIfNeeded(app, StudioStore(app).states.first())
                    }
                    if (result is EngineResult.Failed) {
                        Log.w(
                            "Pointify",
                            "Could not reapply pointer after boot: ${result.reason}"
                        )
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
