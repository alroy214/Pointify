package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.alroy.pointify.engine.EnablerStatus
import com.alroy.pointify.engine.PointerEngine
import com.alroy.pointify.engine.SamsungEngine
import com.alroy.pointify.engine.readAvailability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private const val AVAILABILITY_POLL_MS = 2_000L

internal enum class StudioEngineAvailability {
    Checking,
    Available,
    EnablerRequired,
    Unavailable;

    companion object {
        fun resolved(available: Boolean, enabler: EnablerStatus.Snapshot? = null) = when {
            available -> Available
            enabler?.let { !it.installed || it.supported && !it.active } == true -> EnablerRequired
            else -> Unavailable
        }
    }
}

/** The injected engine can perform Binder I/O; never query it during composition. */
@Composable
internal fun rememberEngineAvailability(engine: PointerEngine): StudioEngineAvailability {
    if (!engine.requiresBackgroundIpc) return StudioEngineAvailability.resolved(engine.available)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current.applicationContext
    val availability by produceState(
        StudioEngineAvailability.Checking,
        engine,
        lifecycle,
        context
    ) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                while (isActive) {
                    val available = engine.readAvailability()
                    val enabler = if (!available && engine is SamsungEngine &&
                        GITHUB_ENABLER_HELP
                    ) {
                        withContext(Dispatchers.IO) { EnablerStatus.read(context) }
                    } else {
                        null
                    }
                    value = StudioEngineAvailability.resolved(available, enabler)
                    delay(AVAILABILITY_POLL_MS)
                }
            } finally {
                value = StudioEngineAvailability.Checking
            }
        }
    }
    return availability
}
