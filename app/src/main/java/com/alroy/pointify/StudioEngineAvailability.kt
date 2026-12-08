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

/** The injected engine can perform Binder I/O; never query it during composition. */
@Composable
internal fun rememberEngineAvailable(engine: PointerEngine): Boolean {
    if (!engine.requiresBackgroundIpc) return engine.available
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val available by produceState(false, engine, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                while (isActive) {
                    value = engine.readAvailability()
                    delay(AVAILABILITY_POLL_MS)
                }
            } finally {
                value = false
            }
        }
    }
    return available
}
