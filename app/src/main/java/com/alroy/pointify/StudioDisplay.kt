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
import com.alroy.pointify.engine.PointerEngine
import com.alroy.pointify.engine.SamsungEngine

internal data class DisplaySpec(
    val id: Int,
    val name: String,
    val density: Float,
    val flags: Int,
    val state: Int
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
    val target: DisplaySpec?,
    val current: Display?,
    val external: Boolean,
    val density: Float,
    val tabletScale: Float,
    val externalScale: Float
) {
    val hasExternalDisplay: Boolean
        get() = external || displays.any { it.id != Display.DEFAULT_DISPLAY }

    val pointerDensity: Float
        get() = PointerRenderer.profileDensity(density, external, tabletScale, externalScale)

    fun logApply(design: PointerDesign) {
        val factor = if (external) externalScale else tabletScale
        Log.i(
            "Pointify",
            "Apply: display=${target?.id ?: current?.displayId} " +
                "name=${target?.name ?: current?.name} external=$external density=$density " +
                "factor=$factor bitmapPx=${PointerRenderer.pixelSize(design, pointerDensity)} " +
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
                    "flags=0x${display.flags.toString(16)}; state=${display.state}; " +
                    "selectable=${displays.any { it.id == display.id }}"
            )
        }
        appendLine("Tablet scale=$tabletScale; external scale=$externalScale")
        appendLine("Current display=${current?.displayId}; selected reference=${target?.id}")
        appendLine("Requested bitmap=${PointerRenderer.pixelSize(design, pointerDensity)} px")
        if (engine is SamsungEngine) appendLine(engine.describePointerApis())
    }
}

private fun readDisplays(context: Context, manager: DisplayManager): List<DisplaySpec> =
    manager.displays.mapNotNull { display ->
        runCatching {
            DisplaySpec(
                display.displayId,
                display.name,
                context.createDisplayContext(display).resources.displayMetrics.density,
                display.flags,
                display.state
            )
        }.getOrNull()
    }

/** Own the display listener for exactly the lifetime of the visible composition. */
@Composable
internal fun rememberStudioDisplay(
    referenceId: Int?,
    tabletScale: Float,
    externalScale: Float
): StudioDisplay {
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
    val target = references.firstOrNull { it.id == referenceId }
    val external =
        (target?.id ?: current?.displayId ?: Display.DEFAULT_DISPLAY) != Display.DEFAULT_DISPLAY
    return StudioDisplay(
        references,
        displays,
        target,
        current,
        external,
        target?.density ?: context.resources.displayMetrics.density,
        tabletScale,
        externalScale
    )
}
