package com.alroy.pointify

import android.graphics.Bitmap
import android.graphics.Color
import android.view.PointerIcon
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.engine.EnablerStatus
import com.alroy.pointify.engine.EngineResult
import com.alroy.pointify.engine.SamsungEngine
import com.alroy.pointify.engine.PointerRequests
import com.alroy.pointify.engine.readAvailability
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.core.StudioStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Copied into the main app's test sources only in the disposable integration workflow. */
@RunWith(AndroidJUnit4::class)
class EnablerIntegrationTest {
    @Test fun providerLossRejectsHost() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(EnablerStatus.read(context).installed)
        assertFalse(EnablerStatus.read(context).active)
        assertFalse(SamsungEngine().available)
    }

    @Test fun providerRecoveryRestoresHost() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(EnablerStatus.read(context).active)
        assertEquals(EngineResult.Submitted, SamsungEngine().restore())
    }

    @Test fun leaveCustomPointerForRecovery() {
        val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.MAGENTA)
        assertEquals(EngineResult.Submitted, SamsungEngine().apply(PointerIcon.create(bitmap, 24f, 24f)))
    }

    @Test fun studioRequestsFromMainDispatchToRealBridge() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = StudioStore(context)
        val original = store.states.first()
        val engine = SamsungEngine()
        try {
            withContext(Dispatchers.Main) {
                assertTrue(engine.requiresBackgroundIpc)
                assertTrue(engine.readAvailability())
                assertEquals(
                    EngineResult.Submitted,
                    PointerRequests.apply(PointerRequest(PointerDesign(), 1f), store, LocalImages(context), engine)
                )
                assertEquals(EngineResult.Submitted, PointerRequests.restore(store, engine))
            }
        } finally {
            store.change { original }
        }
    }

    @Test fun existingEngineWorksWithActiveEnabler() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val engine = SamsungEngine()
        assertTrue(EnablerStatus.read(context).installed)
        assertTrue(EnablerStatus.read(context).supported)
        assertTrue(EnablerStatus.read(context).active)
        assertTrue(engine.available)

        fun capture(name: String) {
            Thread.sleep(1500)
            val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
            File(context.cacheDir, "enabler-$name.png").outputStream().use {
                assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            screenshot.recycle()
        }
        fun applyColor(color: Int) {
            val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(color)
            assertEquals(EngineResult.Submitted, engine.apply(PointerIcon.create(bitmap, 24f, 24f)))
        }

        assertEquals(EngineResult.Submitted, engine.restore())
        capture("original")
        try {
            applyColor(Color.MAGENTA)
            capture("magenta")
            applyColor(Color.CYAN)
            capture("cyan")
        } finally {
            assertEquals(EngineResult.Submitted, engine.restore())
        }
        capture("restored")
    }
}
