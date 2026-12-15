package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.alroy.pointify.engine.PointerEngine
import com.alroy.pointify.engine.readAvailability
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private const val AVAILABILITY_POLL_MS = 2_000L

internal enum class StudioEngineAvailability {
    Checking,
    Available,
    Unavailable;

    companion object {
        fun resolved(available: Boolean) = if (available) Available else Unavailable
    }
}

/** The injected engine can perform Binder I/O; never query it during composition. */
@Composable
internal fun rememberEngineAvailability(engine: PointerEngine): StudioEngineAvailability {
    if (!engine.requiresBackgroundIpc) return StudioEngineAvailability.resolved(engine.available)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val availability by produceState(StudioEngineAvailability.Checking, engine, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                while (isActive) {
                    value = StudioEngineAvailability.resolved(engine.readAvailability())
                    delay(AVAILABILITY_POLL_MS)
                }
            } finally {
                value = StudioEngineAvailability.Checking
            }
        }
    }
    return availability
}
