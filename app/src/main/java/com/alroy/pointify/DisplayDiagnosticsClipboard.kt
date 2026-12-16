package com.alroy.pointify

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.engine.PointerEngine

internal fun copyDisplayDiagnostics(
    context: Context,
    display: StudioDisplay,
    design: PointerDesign,
    engine: PointerEngine
): Int = displayDiagnosticsCopyStatus {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
        ?: return@displayDiagnosticsCopyStatus false
    val report = display.diagnostics(design, engine)
    clipboard.setPrimaryClip(ClipData.newPlainText("Pointify diagnostics", report))
    true
}

internal fun displayDiagnosticsCopyStatus(copy: () -> Boolean): Int {
    val copied = try {
        copy()
    } catch (_: RuntimeException) {
        // Clipboard services can be inaccessible or disconnected. Never log a report here.
        false
    }
    return if (copied) {
        R.string.status_diagnostics_copied
    } else {
        R.string.status_diagnostics_copy_failed
    }
}
