package com.alroy.pointify.notifications

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.view.PointerIcon
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.engine.ActivePointerAnimationService
import com.alroy.pointify.engine.EngineResult
import com.alroy.pointify.engine.PointerEngine
import com.alroy.pointify.engine.PointerRequests
import com.alroy.pointify.engine.stillImagePointerFrames
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29, maxSdkVersion = 32)
class ActiveAnimationForegroundNoticeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun stoppingActiveAnimationRemovesTheFrameworkForegroundNotice() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val identity = PointifyNotification.ACTIVE_POINTER_ANIMATION
        val store = StudioStore(context)
        val images = LocalImages(context)
        val original = store.states.first()
        val request = PointerRequest(PointerDesign(), 1f)
        val frames = AtomicInteger()
        val engine = object : PointerEngine {
            override val available = true

            override fun apply(icon: PointerIcon): EngineResult {
                frames.incrementAndGet()
                return EngineResult.Submitted
            }

            override fun restore(): EngineResult = EngineResult.Submitted
        }
        val session = PointerRequests.GifSession(
            stillImagePointerFrames(request, null),
            request,
            engine,
            continuous = true
        )
        try {
            await("No animation notification before starting") {
                manager.activeNotifications.none { it.id == identity.notificationId }
            }
            store.change { it.copy(lastPointerRequest = request) }
            assertTrue(PointerRequests.gifRequests.begin(session, store))
            compose.runOnIdle {
                assertTrue(ActivePointerAnimationService.request(compose.activity, session))
            }
            await("The service submits an animation frame") { frames.get() > 0 }
            // Android 12 can defer posting a foreground service notice for 10 seconds.
            // Wait for the actual notice before sending Stop, without changing service policy.
            await("Android posts the animation foreground notice", timeoutMs = 25_000) {
                manager.activeNotifications.any {
                    it.id == identity.notificationId &&
                        it.notification.channelId == identity.channelId &&
                        (it.notification.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0
                }
            }

            // The same stop transition the editor sends, not cancellation of the notice itself.
            PointerRequests.gifRequests.end(session, store, images)
            await("Android removes the animation notice after Stop") {
                manager.activeNotifications.none { it.id == identity.notificationId }
            }
            assertEquals(request, store.states.first().lastPointerRequest)
        } finally {
            PointerRequests.gifRequests.end(session, store, images)
            context.stopService(Intent(context, ActivePointerAnimationService::class.java))
            BackgroundWorkNotifications.dismissOffer(BackgroundWorkKind.ANIMATION)
            store.change { original }
        }
    }

    private suspend fun await(
        description: String,
        timeoutMs: Long = 10_000,
        condition: () -> Boolean
    ) {
        val reached = withTimeoutOrNull(timeoutMs) {
            while (!condition()) delay(50)
            true
        }
        assertTrue(description, reached == true)
    }
}
