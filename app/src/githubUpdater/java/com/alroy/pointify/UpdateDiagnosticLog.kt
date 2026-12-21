package com.alroy.pointify

import android.util.Log

/** Isolated updater-proof markers; strings are deliberately bounded and never include data. */
internal object UpdateDiagnosticLog {
    private const val TAG = "PointifyUpdater"

    fun settingsTap() {
        Log.println(Log.WARN, TAG, "settings_download_tap_v2")
    }

    fun enqueued() {
        Log.println(Log.WARN, TAG, "provider=ENQUEUED")
    }

    fun provider(stage: String) {
        Log.println(Log.WARN, TAG, "provider=" + stage)
    }

    fun transferFailure(failure: UpdateFailure) {
        Log.println(Log.WARN, TAG, "stage=" + failure.name)
    }
}
