package com.alroy.pointify.engine

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.alroy.pointify.R
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.recoverOperation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class PointerTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engine by lazy { SamsungEngine() }
    private val store by lazy { StudioStore(applicationContext) }
    private var listening: Job? = null
    private var toggling: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = scope.launch {
            combine(store.states, PointerRequests.gifRequests.state) { state, _ ->
                state
            }.collect { update(it) }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (toggling?.isActive == true) return
        toggling = scope.launch {
            recoverOperation(onFailure = { update(store.states.first(), failed = true) }) {
                val result = PointerRequests.toggle(
                    store,
                    LocalImages(this@PointerTileService),
                    engine
                )
                val state = store.states.first()
                Log.i(
                    "Pointify",
                    "Tile toggle result=$result active=${state.lastPointerRequest != null}"
                )
                if (result == EngineResult.Submitted) {
                    if (state.lastPointerRequest == null) {
                        stopService(
                            Intent(this@PointerTileService, AdaptiveScalingService::class.java)
                        )
                    } else {
                        AdaptiveScalingService.startIfNeeded(this@PointerTileService, state)
                    }
                }
                update(state, failed = result is EngineResult.Failed)
            }
        }
    }

    private suspend fun update(state: StudioState, failed: Boolean = false) {
        val available = engine.readAvailability()
        qsTile?.apply {
            val active =
                state.lastPointerRequest != null || PointerRequests.gifRequests.state.value != null
            label = getString(R.string.pointify_tile_label)
            this.state = when {
                !available -> Tile.STATE_UNAVAILABLE
                active -> Tile.STATE_ACTIVE
                state.disabledPointerRequest != null -> Tile.STATE_INACTIVE
                else -> Tile.STATE_UNAVAILABLE
            }
            subtitle = getString(
                when {
                    failed -> R.string.pointify_tile_failed
                    !available -> R.string.pointify_tile_unavailable
                    active -> R.string.pointify_tile_enabled
                    state.disabledPointerRequest != null -> R.string.pointify_tile_disabled
                    else -> R.string.pointify_tile_no_design
                }
            )
            updateTile()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
