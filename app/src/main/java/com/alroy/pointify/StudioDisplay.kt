package com.alroy.pointify

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.engine.ConnectedDisplays
import com.alroy.pointify.engine.PointerEngine
import com.alroy.pointify.engine.SamsungEngine
import com.alroy.pointify.engine.displayPointerDensity
import com.alroy.pointify.engine.displayPointerFactor
import com.alroy.pointify.engine.exactDisplayScaleOverride

internal data class DisplaySpec(
    val id: Int,
    val name: String,
    val density: Float,
    val flags: Int,
    val state: Int,
    val fingerprint: String? = null
)

/** Public Android flags identify candidates, not proof of a physical display. */
internal fun isDisplayReference(display: DisplaySpec, currentId: Int?): Boolean =
    display.id == Display.DEFAULT_DISPLAY || display.id == currentId ||
        (
            display.flags and Display.FLAG_PRIVATE == 0 &&
                display.flags and Display.FLAG_PRESENTATION != 0 &&
                display.state == Display.STATE_ON
            )

internal data class StudioDisplay(
    val displays: List<DisplaySpec>,
    val observedDisplays: List<DisplaySpec>,
    val current: Display?,
    val external: Boolean,
    val density: Float,
    val scaleOverride: Float? = null
) {
    fun pointerDensity(design: PointerDesign): Float =
        displayPointerDensity(design, density, external, scaleOverride)

    private fun bitmapPixels(design: PointerDesign): Int =
        PointerRenderer.pixelSize(design, pointerDensity(design))

    fun logApply(design: PointerDesign) {
        val factor = displayPointerFactor(design, external, scaleOverride)
        Log.i(
            "Pointify",
            "Apply: display=${current?.displayId} " +
                "name=${current?.name} external=$external density=$density " +
                "factor=$factor bitmapPx=${bitmapPixels(design)} " +
                "mode=${current?.mode?.physicalWidth}x${current?.mode?.physicalHeight}"
        )
    }

    // Diagnostics are deliberately locale-independent, not part of translated UI.
    fun diagnostics(design: PointerDesign, engine: PointerEngine): String = buildString {
        appendLine("Pointify display diagnostics")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}; API ${Build.VERSION.SDK_INT}")
        appendLine("Firmware: ${Build.DISPLAY}; security patch=${Build.VERSION.SECURITY_PATCH}")
        observedDisplays.forEach { display ->
            appendLine(
                "Display ${display.id}: density=${display.density}; name=${display.name}; " +
                    "flags=0x${Integer.toHexString(display.flags)}; state=${display.state}; " +
                    "selectable=${displays.any { it.id == display.id }}"
            )
        }
        appendLine(
            "Default scale=${design.defaultScale}; " +
                "external override=${design.externalScaleOverride}"
        )
        appendLine("Current display=${current?.displayId}; automatic Apply reference")
        appendLine(
            "Selected display factor=${displayPointerFactor(design, external, scaleOverride)}"
        )
        appendLine("Requested bitmap=${bitmapPixels(design)} px")
        if (engine is SamsungEngine) appendLine(engine.describePointerApis())
    }
}

private fun readDisplays(context: Context, manager: DisplayManager): List<DisplaySpec> {
    val identified = runCatching { ConnectedDisplays.read(context) }.getOrDefault(emptyMap())
    return manager.displays.mapNotNull { display ->
        runCatching {
            DisplaySpec(
                display.displayId,
                display.name,
                context.createDisplayContext(display).resources.displayMetrics.density,
                display.flags,
                display.state,
                identified[display.displayId]?.fingerprint
            )
        }.getOrNull()
    }
}

/** Own the display listener for exactly the lifetime of the visible composition. */
@Composable
internal fun rememberStudioDisplay(scaleOverrides: Map<String, Float>): StudioDisplay {
    val context = LocalContext.current
    val manager =
        remember(context) { requireNotNull(context.getSystemService(DisplayManager::class.java)) }
    var displays by remember(context, manager) { mutableStateOf(readDisplays(context, manager)) }
    DisposableEffect(context, manager) {
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {
                displays = readDisplays(context, manager)
            }
            override fun onDisplayRemoved(displayId: Int) {
                displays =
                    readDisplays(context, manager)
            }
            override fun onDisplayChanged(displayId: Int) {
                displays =
                    readDisplays(context, manager)
            }
        }
        manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        onDispose { manager.unregisterDisplayListener(listener) }
    }
    val current = LocalView.current.display
    val references = displays.filter { isDisplayReference(it, current?.displayId) }
    val currentSpec = displays.firstOrNull { it.id == current?.displayId }
    val external = (current?.displayId ?: Display.DEFAULT_DISPLAY) != Display.DEFAULT_DISPLAY
    return StudioDisplay(
        references,
        displays,
        current,
        external,
        currentSpec?.density ?: context.resources.displayMetrics.density,
        exactDisplayScaleOverride(currentSpec?.fingerprint, scaleOverrides)
    )
}
