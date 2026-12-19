package com.alroy.pointify.notifications

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class BackgroundWorkKind { UPDATE, DOWNLOAD, ANIMATION, DISPLAY_SIZE }

internal enum class BackgroundWorkNoticeChoice { NOT_ASKED, OFF, ON }

/** User consent only. This preference must never control whether background work runs. */
internal object BackgroundWorkNotifications {
    private const val PREFS = "optional_background_work_notices"
    private const val CHOICE = "choice"
    private const val PERMISSION_ATTEMPTED = "permission_attempted"

    private val nextOffer = MutableStateFlow<BackgroundWorkKind?>(null)
    val offerState = nextOffer.asStateFlow()

    fun enabled(context: Context): Boolean = choice(context) == BackgroundWorkNoticeChoice.ON

    fun choice(context: Context): BackgroundWorkNoticeChoice = choice(prefs(context))

    /** Call only for accepted work started by the user in visible app UI, never for a worker tick. */
    @Synchronized
    fun offer(context: Context, kind: BackgroundWorkKind) {
        if (choice(context) == BackgroundWorkNoticeChoice.NOT_ASKED) {
            nextOffer.compareAndSet(null, kind)
        }
    }

    /** Close this offer without persisting a decision. */
    @Synchronized
    fun dismissOffer(kind: BackgroundWorkKind) {
        nextOffer.compareAndSet(kind, null)
    }

    /** Persist the global choice and return whether this explicit opt-in may prompt Android once. */
    @Synchronized
    fun choose(context: Context, enabled: Boolean): Boolean {
        val store = prefs(context)
        val request = needsBackgroundWorkPermission(
            enabled = enabled,
            permissionRequired = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            permissionGranted = PointifyNoticeDispatcher.granted(context),
            alreadyRequested = store.getBoolean(PERMISSION_ATTEMPTED, false)
        )
        val choice = if (enabled) BackgroundWorkNoticeChoice.ON else BackgroundWorkNoticeChoice.OFF
        store.edit().putString(CHOICE, choice.name).apply {
            if (request) putBoolean(PERMISSION_ATTEMPTED, true)
        }.apply()
        if (!enabled) PointifyNoticeDispatcher.clear(context, PointifyNotification.UPDATE_DOWNLOAD)
        nextOffer.value = null
        return request
    }

    private fun choice(store: SharedPreferences): BackgroundWorkNoticeChoice {
        val saved = store.getString(CHOICE, null)
        return BackgroundWorkNoticeChoice.entries.firstOrNull { it.name == saved }
            ?: BackgroundWorkNoticeChoice.NOT_ASKED
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

internal fun needsBackgroundWorkPermission(
    enabled: Boolean,
    permissionRequired: Boolean,
    permissionGranted: Boolean,
    alreadyRequested: Boolean
): Boolean = enabled && permissionRequired && !permissionGranted && !alreadyRequested
