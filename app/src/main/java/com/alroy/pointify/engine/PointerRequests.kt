package com.alroy.pointify.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.core.StudioStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal object PointerRequests {
    private val lock = Mutex()

    suspend fun apply(request: PointerRequest, store: StudioStore, images: LocalImages, engine: PointerEngine) =
        lock.withLock {
            submit(request, images, engine).also { result ->
                if (result == EngineResult.Submitted) store.change { it.copy(lastPointerRequest = request) }
            }
        }

    suspend fun restore(store: StudioStore, engine: PointerEngine) = lock.withLock {
        withContext(Dispatchers.Main.immediate) { engine.restore() }.also { result ->
            if (result == EngineResult.Submitted) store.change { it.copy(lastPointerRequest = null) }
        }
    }

    suspend fun factoryReset(store: StudioStore, engine: PointerEngine) = lock.withLock {
        store.change { com.alroy.pointify.core.StudioState() }
        withContext(Dispatchers.Main.immediate) {
            if(engine.available) engine.restore() else EngineResult.Failed("Native pointer API unavailable.")
        }
    }

    suspend fun onBoot(store: StudioStore, images: LocalImages, engine: PointerEngine) = lock.withLock {
        val state = store.states.first()
        val request = state.lastPointerRequest
        if (state.remouseOnBoot && request != null) submit(request, images, engine) else null
    }

    private suspend fun submit(request: PointerRequest, images: LocalImages, engine: PointerEngine): EngineResult {
        val rendered = withContext(Dispatchers.IO) {
            PointerRenderer.render(request.design, request.density, images.get(request.design.imageId))
        }
        Log.i("Pointify", "Submitting native pointer globally: density=${request.density}, bitmap=${rendered.bitmap.width}x${rendered.bitmap.height}, hotspot=${rendered.x},${rendered.y}")
        return withContext(Dispatchers.Main.immediate) { engine.apply(rendered.icon()) }
    }
}

class RemouseOnBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val result = withTimeout(8_000) {
                    PointerRequests.onBoot(StudioStore(app), LocalImages(app), SamsungEngine())
                }
                if (result is EngineResult.Failed) Log.w("Pointify", "Could not reapply pointer after boot: ${result.reason}")
            } catch (error: Exception) {
                Log.w("Pointify", "Could not reapply pointer after boot: ${error.javaClass.simpleName}")
            } finally {
                pending.finish()
            }
        }
    }
}
