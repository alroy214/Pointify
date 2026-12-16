package com.alroy.pointify.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.alroy.pointify.MainActivity
import com.alroy.pointify.R
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.recoverOperation
import com.alroy.pointify.notifications.PointifyNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Plays the in-memory effect through the normal cursor setter, with no display/Binder probe. */
internal class ActivePointerAnimationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var playback: Job? = null
    private var playing: PointerRequests.GifSession? = null
    private var latestStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val session = PointerRequests.gifRequests.state.value?.takeIf { it.continuous }
        latestStartId = startId
        if (session == null) {
            playback?.cancel()
            // A toggle/restore may retire the session before Android delivers its start.
            // Complete the foreground-service handshake even though there is nothing to play.
            try {
                promote()
            } catch (error: RuntimeException) {
                Log.w(TAG, "Could not promote retired animation start", error)
            }
            stopSelf(startId)
        } else if (playing !== session || playback?.isActive != true) {
            startPlayback(session)
        }
        return START_NOT_STICKY
    }

    private fun startPlayback(session: PointerRequests.GifSession) {
        playback?.cancel()
        playing = session
        val app = applicationContext
        playback = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                recoverOperation<Unit>(onFailure = { Log.w(TAG, "Cursor animation stopped", it) }) {
                    promote()
                    play(session)
                }
            } finally {
                withContext(NonCancellable) {
                    recoverOperation<Unit>(propagateCancellation = false, onFailure = {
                        Log.w(TAG, "Could not restore the static pointer", it)
                    }) {
                        PointerRequests.gifRequests.end(session, StudioStore(app), LocalImages(app))
                    }
                    if (playing === session) {
                        playing = null
                        stopSelf(latestStartId)
                    }
                }
            }
        }
    }

    private suspend fun play(session: PointerRequests.GifSession) {
        val density = session.request.density
        val size = PointerRenderer.pixelSize(session.request.design, density)
        var announced = false
        while (PointerRequests.gifRequests.state.value === session) {
            val index = session.timeline.next(SystemClock.elapsedRealtime(), size)
            if (index != null) {
                val icon = withContext(Dispatchers.Default) { session.renderFrame(index, density) }
                if (PointerRequests.gifRequests.submit(session, icon, session.rollback)) {
                    session.timeline.submitted(SystemClock.elapsedRealtime(), index, size)
                    if (!announced) {
                        // Report an active animation only after the backend accepts a frame.
                        val kind = PointifyNotification.ACTIVE_POINTER_ANIMATION
                        try {
                            getSystemService(NotificationManager::class.java)?.notify(
                                kind.notificationId,
                                notification(getString(R.string.active_pointer_animation_notification))
                            )
                        } catch (error: SecurityException) {
                            // Notification permission must not stop an already-applied cursor.
                            Log.w(TAG, "Active cursor notification unavailable", error)
                        }
                        announced = true
                    }
                }
            }
            delay(POLL_MS)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun promote() {
        val kind = PointifyNotification.ACTIVE_POINTER_ANIMATION
        val label = getString(R.string.active_pointer_animation_notification)
        val manager = requireNotNull(getSystemService(NotificationManager::class.java))
        manager.createNotificationChannel(
            NotificationChannel(kind.channelId, label, NotificationManager.IMPORTANCE_LOW)
        )
        startForeground(
            kind.notificationId,
            notification(getString(R.string.status_pointer_animation_requested))
        )
    }

    private fun notification(title: String): Notification {
        val kind = PointifyNotification.ACTIVE_POINTER_ANIMATION
        val open = PendingIntent.getActivity(
            this,
            kind.notificationId,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, kind.channelId)
            .setContentTitle(title)
            .setSmallIcon(R.drawable.ic_pointify_tile)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "PointifyPointerAnimation"
        private const val POLL_MS = 32L

        fun request(context: Context): Boolean = try {
            context.startForegroundService(
                Intent(context, ActivePointerAnimationService::class.java)
            )
            true
        } catch (error: IllegalStateException) {
            Log.w(TAG, "Cursor animation could not start", error)
            false
        } catch (error: SecurityException) {
            Log.w(TAG, "Cursor animation start denied", error)
            false
        }
    }
}
