package com.alroy.pointify.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import com.alroy.pointify.MainActivity
import com.alroy.pointify.R
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerRenderer
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.recoverOperation
import com.alroy.pointify.notifications.BackgroundWorkKind
import com.alroy.pointify.notifications.BackgroundWorkNotifications
import com.alroy.pointify.notifications.PointifyNotification
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class ScalingStartResult { INACTIVE, AWAITING_DISPLAY, REQUESTED, BLOCKED }

/** Track a pointer display only when the device exposes a known read capability. */
internal class AdaptiveScalingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var started = false
    private var applied = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isSupported() || (!started && !promoteToForeground())) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!started) {
            started = true
            scope.launch {
                try {
                    track()
                } catch (error: ReflectiveOperationException) {
                    fail(error)
                } catch (error: RemoteException) {
                    fail(error)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: IllegalStateException) {
                    fail(error)
                } catch (error: IllegalArgumentException) {
                    fail(error)
                } catch (error: SecurityException) {
                    fail(error)
                }
            }
        }
        return if (PointerRequests.gifRequests.state.value ==
            null
        ) {
            START_STICKY
        } else {
            START_NOT_STICKY
        }
    }

    private fun promoteToForeground(): Boolean = try {
        startForeground(PointifyNotification.ADAPTIVE_SCALING.notificationId, notification())
        true
    } catch (error: IllegalStateException) {
        rejectPromotion(error)
    } catch (error: IllegalArgumentException) {
        rejectPromotion(error)
    } catch (error: SecurityException) {
        rejectPromotion(error)
    }

    private fun rejectPromotion(error: Exception): Boolean {
        Log.w(TAG, "Foreground promotion rejected", error)
        return false
    }

    private fun fail(error: Throwable) {
        Log.w(TAG, "Adaptive scaling stopped", error)
        stopSelf()
    }

    override fun onDestroy() {
        val session = PointerRequests.gifRequests.state.value
        if (session != null && !session.continuous) {
            val app = applicationContext
            scope.launch(NonCancellable) {
                recoverOperation<Unit>(propagateCancellation = false, onFailure = { error ->
                    Log.w(TAG, "GIF shutdown rollback failed", error)
                }) {
                    PointerRequests.gifRequests.end(session, StudioStore(app), LocalImages(app))
                }
            }
        }
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun track() {
        val store = StudioStore(this)
        val images = LocalImages(this)
        val engine = SamsungEngine()
        val binder = withContext(Dispatchers.IO) { openInputBinder() }
        combine(
            store.states.distinctUntilChangedBy {
                Triple(it.lastPointerRequest, it.adaptiveScalingEnabled, it.displayScaleOverrides)
            },
            displayChanges(this),
            PointerRequests.gifRequests.state
        ) { state, displays, gif ->
            Triple(state, displays, gif)
        }.collectLatest { (state, displays, gif) ->
            if (gif != null) {
                // Ordinary playback owns native writes until this session ends.
                if (!gif.continuous) {
                    trackGif(
                        gif,
                        effectiveDensities(gif.request, displays, state.displayScaleOverrides),
                        binder,
                        engine
                    )
                }
                return@collectLatest
            }
            val request = state.lastPointerRequest
            val densities = request?.let {
                effectiveDensities(it, displays, state.displayScaleOverrides)
            }.orEmpty()
            if (request == null || !state.adaptiveScalingEnabled ||
                !needsTracking(request, densities)
            ) {
                if (applied && request != null) {
                    restoreReference(request, densities, store, images, engine)
                }
                applied = false
                stopSelf()
            } else {
                trackDisplays(request, densities, binder, store, images, engine)
            }
        }
    }

    private suspend fun trackGif(
        gif: PointerRequests.GifSession,
        densities: Map<Int, Float>,
        binder: IBinder,
        engine: PointerEngine
    ) {
        val timeline = gif.timeline
        var previousDisplay: Int? = null
        while (PointerRequests.gifRequests.state.value === gif &&
            SystemClock.elapsedRealtime() - gif.startedMs < GIF_TRIAL_MS
        ) {
            val id = withContext(Dispatchers.IO) { readPointerDisplay(binder) }
            val density = if (id ==
                Display.DEFAULT_DISPLAY
            ) {
                densities[id] ?: gif.request.density
            } else {
                densities[id]
            }
            val now = SystemClock.elapsedRealtime()
            val settled = previousDisplay == id
            previousDisplay = id.takeIf { density != null }
            if (density != null && settled) {
                val size = PointerRenderer.pixelSize(gif.request.design, density)
                val index = timeline.next(now, size)
                if (index != null) {
                    val icon = withContext(Dispatchers.Default) { gif.renderFrame(index, density) }
                    if (PointerRequests.gifRequests.submit(gif, icon, engine)) {
                        timeline.submitted(SystemClock.elapsedRealtime(), index, size)
                    }
                }
            }
            delay(POLL_MS)
        }
        PointerRequests.gifRequests.end(gif, StudioStore(this), LocalImages(this))
    }

    private suspend fun restoreReference(
        request: PointerRequest,
        densities: Map<Int, Float>,
        store: StudioStore,
        images: LocalImages,
        engine: PointerEngine
    ) {
        val density = when {
            densities.size > 1 -> request.density
            else -> densities[Display.DEFAULT_DISPLAY] ?: request.density
        }
        val icon = PointerRequests.renderIcon(request.copy(density = density), images)
        withTimeoutOrNull(RESTORE_TIMEOUT_MS) {
            while (PointerRequests.adaptiveSubmit(request, icon, store, engine) == null) {
                delay(POLL_MS)
            }
        }
    }

    private suspend fun trackDisplays(
        request: PointerRequest,
        densities: Map<Int, Float>,
        binder: IBinder,
        store: StudioStore,
        images: LocalImages,
        engine: PointerEngine
    ) {
        val icons = densities.values.distinctBy {
            PointerRenderer.pixelSize(request.design, it)
        }
            .associate { density ->
                PointerRenderer.pixelSize(request.design, density) to
                    PointerRequests.renderIcon(request.copy(density = density), images)
            }
        val plan = densities.mapValues { PointerRenderer.pixelSize(request.design, it.value) }
        val handoff = DisplaySizeHandoff(plan)
        Log.i(TAG, "Tracking native cursor size: $plan")
        while (true) {
            val display = withContext(Dispatchers.IO) { readPointerDisplay(binder) }
            val size = handoff.next(display, PointerRequests.nativeRevision)
            if (size != null) {
                val revision = PointerRequests.adaptiveSubmit(
                    request,
                    icons.getValue(size),
                    store,
                    engine
                )
                if (revision != null) {
                    applied = true
                    handoff.submitted(size, revision)
                    offerAfterAcceptedDisplaySize(request)
                    Log.i(TAG, "Applied display=$display size=$size")
                }
            }
            // Unknown display IDs (e.g. handoff) retain the last known cursor.
            delay(POLL_MS)
        }
    }

    private fun notification(): Notification {
        val manager = requireNotNull(getSystemService(NotificationManager::class.java))
        manager.createNotificationChannel(
            NotificationChannel(
                PointifyNotification.ADAPTIVE_SCALING.channelId,
                getString(R.string.adaptive_scaling_channel),
                NotificationManager.IMPORTANCE_LOW
            )
        )
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, PointifyNotification.ADAPTIVE_SCALING.channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(getString(R.string.adaptive_scaling_notification))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "PointifyScaling"
        private const val POLL_MS = 33L
        private const val GIF_TRIAL_MS = 15_000L
        private const val RESTORE_TIMEOUT_MS = 1_000L
        private const val VERIFIED_API = 37
        private const val VERIFIED_TRANSACTION = 68
        private const val DESCRIPTOR = "android.hardware.input.IInputManager"

        private val namedDisplayReader by lazy { findNamedDisplayReader() }

        fun isSupported(): Boolean = namedDisplayReader != null || verifiedFallback()

        private fun verifiedFallback(): Boolean =
            Build.MODEL == "SM-X840" && Build.VERSION.SDK_INT == VERIFIED_API &&
                (Build.DISPLAY + Build.FINGERPRINT + Build.VERSION.INCREMENTAL)
                    .contains("X840XXU2AZJA")

        private fun findNamedDisplayReader(): Pair<Method, Method>? = try {
            val type = Class.forName(DESCRIPTOR)
            val getter = type.getMethod("getDisplayIdForPointerIcon")
            val stub = Class.forName(DESCRIPTOR + "\$Stub")
            val asInterface = stub.getMethod("asInterface", IBinder::class.java)
            if (getter.returnType == Int::class.javaPrimitiveType &&
                !Modifier.isStatic(getter.modifiers) &&
                Modifier.isStatic(asInterface.modifiers) &&
                asInterface.returnType == type
            ) {
                asInterface to getter
            } else {
                null
            }
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: SecurityException) {
            null
        }

        private fun openInputBinder(): IBinder {
            check(isSupported())
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java).invoke(null, "input") as? IBinder
            checkNotNull(binder) { "Input binder unavailable" }
            check(binder.interfaceDescriptor == DESCRIPTOR)
            return binder
        }

        private fun readPointerDisplay(binder: IBinder): Int {
            val named = namedDisplayReader
            if (named != null) {
                val (asInterface, getter) = named
                val input = checkNotNull(asInterface.invoke(null, binder))
                return getter.invoke(input) as Int
            }
            check(verifiedFallback())
            return readVerifiedPointerDisplay(binder)
        }

        private fun readVerifiedPointerDisplay(binder: IBinder): Int {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR)
                check(binder.transact(VERIFIED_TRANSACTION, data, reply, 0))
                reply.readException()
                return reply.readInt()
            } finally {
                reply.recycle()
                data.recycle()
            }
        }

        fun displayChanges(context: Context) = callbackFlow {
            val manager = requireNotNull(context.getSystemService(DisplayManager::class.java))
            fun refresh() {
                trySend(ConnectedDisplays.read(context))
            }
            val listener = object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) = refresh()
                override fun onDisplayRemoved(displayId: Int) = refresh()
                override fun onDisplayChanged(displayId: Int) = refresh()
            }
            manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
            refresh()
            awaitClose { manager.unregisterDisplayListener(listener) }
        }.distinctUntilChanged()

        private fun effectiveDensities(
            request: PointerRequest,
            displays: Map<Int, ConnectedDisplay>,
            overrides: Map<String, Float>
        ): Map<Int, Float> = displays.filterValues {
            it.id == Display.DEFAULT_DISPLAY || it.active
        }.mapValues { (id, display) ->
            displayPointerDensity(
                request.design,
                display.density,
                id != Display.DEFAULT_DISPLAY,
                exactDisplayScaleOverride(display.fingerprint, overrides)
            )
        }

        private fun needsTracking(request: PointerRequest, densities: Map<Int, Float>): Boolean =
            Display.DEFAULT_DISPLAY in densities &&
                densities.values.map {
                    PointerRenderer.pixelSize(request.design, it)
                }.distinct().size > 1

        private data class DisplayOffer(
            val owner: WeakReference<ComponentActivity>,
            val request: PointerRequest
        )

        private var displayOffer: DisplayOffer? = null

        private fun offerAfterAcceptedDisplaySize(request: PointerRequest) {
            val offer = displayOffer?.takeIf { it.request == request } ?: return
            displayOffer = null
            val owner = offer.owner.get() ?: return
            if (owner.lifecycle.currentState == Lifecycle.State.RESUMED) {
                BackgroundWorkNotifications.offer(owner, BackgroundWorkKind.DISPLAY_SIZE)
            }
        }

        fun startIfNeeded(context: Context, state: StudioState): ScalingStartResult {
            val request = state.lastPointerRequest?.takeIf {
                isSupported() && state.adaptiveScalingEnabled
            } ?: return ScalingStartResult.INACTIVE
            val densities = effectiveDensities(
                request,
                ConnectedDisplays.read(context),
                state.displayScaleOverrides
            )
            return if (needsTracking(request, densities)) {
                requestForegroundWithNotice(context, request)
            } else {
                ScalingStartResult.AWAITING_DISPLAY
            }
        }

        private fun requestForegroundWithNotice(
            context: Context,
            request: PointerRequest
        ): ScalingStartResult {
            val pending = (context as? ComponentActivity)
                ?.takeIf { it.lifecycle.currentState == Lifecycle.State.RESUMED }
                ?.let { DisplayOffer(WeakReference(it), request) }
            displayOffer = pending
            return requestForegroundStart(context).also { result ->
                if (result != ScalingStartResult.REQUESTED && displayOffer === pending) {
                    displayOffer = null
                }
            }
        }

        fun startGif(context: Context): ScalingStartResult = if (isSupported()) {
            requestForegroundStart(context)
        } else {
            ScalingStartResult.BLOCKED
        }

        private fun requestForegroundStart(context: Context): ScalingStartResult = try {
            context.startForegroundService(Intent(context, AdaptiveScalingService::class.java))
            Log.i(TAG, "Foreground start requested")
            ScalingStartResult.REQUESTED
        } catch (error: IllegalStateException) {
            Log.w(TAG, "Foreground start not allowed", error)
            ScalingStartResult.BLOCKED
        } catch (error: SecurityException) {
            Log.w(TAG, "Foreground start denied", error)
            ScalingStartResult.BLOCKED
        }
    }
}
