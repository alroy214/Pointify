package com.alroy.pointify.core

import android.os.Looper
import android.view.PointerIcon
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.engine.EngineResult
import com.alroy.pointify.engine.PointerEngine
import com.alroy.pointify.engine.PointerRequests
import com.alroy.pointify.engine.readAvailability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PointerDispatchTest {
    @Test
    fun injectedRequestsAndAvailabilityStayOffMain() = runBlocking {
        verifyDispatch(background = true)
    }

    @Test
    fun existingNativeRouteRemainsOnMain() = runBlocking {
        verifyDispatch(background = false)
    }

    private suspend fun verifyDispatch(background: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = StudioStore(context)
        val original = store.states.first()
        val images = LocalImages(context)
        val engine = ThreadCheckingEngine(background)
        try {
            withContext(Dispatchers.Main) {
                assertTrue(engine.readAvailability())
                val request = PointerRequest(PointerDesign(), 1f)
                assertEquals(
                    EngineResult.Submitted,
                    PointerRequests.apply(request, store, images, engine)
                )
                assertEquals(EngineResult.Submitted, PointerRequests.restore(store, engine))
            }
        } finally {
            store.change { original }
        }
    }

    private class ThreadCheckingEngine(override val requiresBackgroundIpc: Boolean) :
        PointerEngine {
        override val available: Boolean
            get() {
                checkThread()
                return true
            }

        override fun apply(icon: PointerIcon): EngineResult {
            checkThread()
            return EngineResult.Submitted
        }

        override fun restore(): EngineResult {
            checkThread()
            return EngineResult.Submitted
        }

        private fun checkThread() {
            assertEquals(!requiresBackgroundIpc, Looper.myLooper() == Looper.getMainLooper())
        }
    }
}
