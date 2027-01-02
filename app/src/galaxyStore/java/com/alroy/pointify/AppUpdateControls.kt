package com.alroy.pointify

import androidx.compose.runtime.Composable

/** Galaxy Store manages updates for this distribution. */
@Composable
@Suppress("UNUSED_PARAMETER")
internal fun AppUpdateControls(
    modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier
) = Unit

/** The Galaxy Store distribution does not query an independent update server. */
internal object ForegroundUpdateChecks {
    const val OPEN_UPDATES = "com.alroy.pointify.OPEN_APP_UPDATES"

    val canOpen: (android.content.Context) -> Boolean = { false }

    @Suppress("UNUSED_PARAMETER")
    suspend fun observe(context: android.content.Context) = Unit
}
