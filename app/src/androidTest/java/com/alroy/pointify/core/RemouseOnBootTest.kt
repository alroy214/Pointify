package com.alroy.pointify.core

import android.view.PointerIcon
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.engine.EngineResult
import com.alroy.pointify.engine.PointerEngine
import com.alroy.pointify.engine.PointerRequests
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RemouseOnBootTest {
    @Test fun onlyReappliesOptedInRequestUntilRestored() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = StudioStore(context)
        val images = LocalImages(context)
        val engine = RecordingEngine()
        store.change { it.copy(remouseOnBoot = false, lastPointerRequest = null) }
        try {
            val pointer = PointerRequest(PointerDesign().withShape(Shape.ClassicArrow), 3f)
            assertEquals(EngineResult.Submitted, PointerRequests.apply(pointer, store, images, engine))
            assertNull(PointerRequests.onBoot(StudioStore(context), images, engine))
            assertEquals(1, engine.applies)

            store.change { it.copy(remouseOnBoot = true, draft = PointerDesign().withShape(Shape.Ring)) }
            assertEquals(EngineResult.Submitted, PointerRequests.onBoot(StudioStore(context), images, engine))
            assertEquals(2, engine.applies)

            assertEquals(EngineResult.Submitted, PointerRequests.restore(store, engine))
            assertNull(PointerRequests.onBoot(StudioStore(context), images, engine))
            assertEquals(2, engine.applies)
        } finally {
            store.change { it.copy(remouseOnBoot = false, lastPointerRequest = null) }
        }
    }

    private class RecordingEngine : PointerEngine {
        override val available = true
        var applies = 0
        override fun apply(icon: PointerIcon): EngineResult {
            applies++
            return EngineResult.Submitted
        }
        override fun restore() = EngineResult.Submitted
    }
}
