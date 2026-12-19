package com.alroy.pointify

import android.os.Looper
import android.view.PointerIcon
import com.alroy.pointify.engine.EngineResult
import com.alroy.pointify.engine.PointerEngine
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnablerAnimationReadinessTest {
    @Test
    fun animationCanStartWhenBackendReadinessIsOnlyAvailableOffMain() = runBlocking {
        val reads = AtomicInteger()
        val engine = backgroundEngine {
            reads.incrementAndGet()
            Looper.myLooper() != Looper.getMainLooper()
        }
        withContext(Dispatchers.Main) {
            assertFalse(engine.available)
            assertTrue(engine.canStartActiveAnimation { true })
        }
        assertEquals(2, reads.get())
    }

    @Test
    fun animationDoesNotStartIfSelectionChangesDuringBackendReadiness() = runBlocking {
        val selected = AtomicBoolean(true)
        val engine = backgroundEngine {
            selected.set(false)
            true
        }
        withContext(Dispatchers.Main) {
            assertFalse(engine.canStartActiveAnimation { selected.get() })
        }
    }

    private fun backgroundEngine(read: () -> Boolean): PointerEngine = object : PointerEngine {
        override val requiresBackgroundIpc = true
        override val available get() = read()
        override fun apply(icon: PointerIcon) = EngineResult.Submitted
        override fun restore() = EngineResult.Submitted
    }
}
