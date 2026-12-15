package com.alroy.pointify

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.alroy.pointify.engine.PointerEngine
import com.alroy.pointify.engine.SamsungEngine
import com.alroy.pointify.engine.readAvailability
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private const val AVAILABILITY_POLL_MS = 2_000L

internal enum class StudioEngineAvailability {
    Checking,
    Available,
    PreviewEnablerHelp,
    OptionalEnablerHelp,
    Unavailable;

    companion object {
        fun resolved(available: Boolean, preview: Boolean = false, mayUseEnabler: Boolean = false) =
            when {
                available -> Available
                preview && mayUseEnabler -> PreviewEnablerHelp
                mayUseEnabler -> OptionalEnablerHelp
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
                    val showEnablerGuide = GITHUB_ENABLER_HELP && engine is SamsungEngine
                    val available = engine.readAvailability()
                    value = StudioEngineAvailability.resolved(
                        available = available,
                        preview =
                        showEnablerGuide && context.packageName.startsWith(PREVIEW_PACKAGE),
                        mayUseEnabler = showEnablerGuide && isPossibleEnablerDevice()
                    )
                    delay(AVAILABILITY_POLL_MS)
                }
            } finally {
                value = StudioEngineAvailability.Checking
            }
        }
    }
    return availability
}

private const val PREVIEW_PACKAGE = "com.alroy.pointify.preview"
private const val MIN_ENABLER_SDK = 29
private const val MAX_ENABLER_SDK = 37

private fun isPossibleEnablerDevice(): Boolean {
    val pixel = Build.MANUFACTURER.equals("Google", ignoreCase = true) &&
        Build.BRAND.equals("google", ignoreCase = true) && Build.MODEL.startsWith("Pixel ")
    val runtime = Build.TYPE == "user" && Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a" &&
        Build.VERSION.SDK_INT in MIN_ENABLER_SDK..MAX_ENABLER_SDK
    return pixel && runtime
}
