package com.alroy.pointify.core

import android.view.PointerIcon
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.engine.EngineResult
import com.alroy.pointify.engine.PointerEngine
import com.alroy.pointify.engine.PointerRequests
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
            assertEquals(
                EngineResult.Submitted,
                PointerRequests.apply(pointer, store, images, engine)
            )
            assertNull(PointerRequests.onBoot(StudioStore(context), images, engine))
            assertEquals(1, engine.applies)

            store.change {
                it.copy(remouseOnBoot = true, draft = PointerDesign().withShape(Shape.Ring))
            }
            assertEquals(
                EngineResult.Submitted,
                PointerRequests.onBoot(StudioStore(context), images, engine)
            )
            assertEquals(2, engine.applies)

            assertEquals(EngineResult.Submitted, PointerRequests.restore(store, engine))
            assertNull(PointerRequests.onBoot(StudioStore(context), images, engine))
            assertEquals(2, engine.applies)
        } finally {
            store.change { it.copy(remouseOnBoot = false, lastPointerRequest = null) }
        }
    }

    @Test fun cancelledPreviewRestoresLastRequestWithoutPersistingCandidate() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = StudioStore(context)
        val images = LocalImages(context)
        val engine = RecordingEngine()
        val previous = PointerRequest(PointerDesign().withShape(Shape.Arrow), 2f)
        val candidate = PointerRequest(PointerDesign().withShape(Shape.Ring), 3f)
        val started = CompletableDeferred<Unit>()
        val restored = CompletableDeferred<EngineResult>()
        try {
            assertEquals(
                EngineResult.Submitted,
                PointerRequests.apply(previous, store, images, engine)
            )
            val job = launch {
                PointerRequests.preview(
                    candidate,
                    store,
                    images,
                    engine,
                    onTick = { started.complete(Unit) },
                    onRollback = { restored.complete(it) }
                )
            }
            try {
                withTimeout(10_000) { started.await() }
                assertEquals(previous, store.states.first().lastPointerRequest)
            } finally {
                job.cancelAndJoin()
            }
            assertEquals(EngineResult.Submitted, withTimeout(5_000) { restored.await() })
            assertEquals(3, engine.applies)
            assertEquals(previous, store.states.first().lastPointerRequest)
        } finally {
            store.change { it.copy(remouseOnBoot = false, lastPointerRequest = null) }
        }
    }

    @Test fun cancelledPreviewWithoutPreviousRequestRestoresSystemDefault() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = StudioStore(context)
        val images = LocalImages(context)
        val engine = RecordingEngine()
        val original = store.states.first()
        val started = CompletableDeferred<Unit>()
        val rolledBack = CompletableDeferred<EngineResult>()
        store.change { it.copy(lastPointerRequest = null) }
        try {
            val candidate = PointerRequest(PointerDesign().withShape(Shape.Ring), 2f)
            val job = launch {
                PointerRequests.preview(
                    candidate,
                    store,
                    images,
                    engine,
                    onTick = { started.complete(Unit) },
                    onRollback = { rolledBack.complete(it) }
                )
            }
            try {
                withTimeout(10_000) { started.await() }
            } finally {
                job.cancelAndJoin()
            }
            assertEquals(EngineResult.Submitted, withTimeout(5_000) { rolledBack.await() })
            assertEquals(1, engine.applies)
            assertEquals(1, engine.restores)
            assertNull(store.states.first().lastPointerRequest)
        } finally {
            store.change { original }
        }
    }

    @Test
    fun cancellationDuringNativeSubmissionStillPersistsAppliedRequest() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = StudioStore(context)
        val original = store.states.first()
        val images = LocalImages(context)
        val request = PointerRequest(PointerDesign().withShape(Shape.Ring), 2f)
        lateinit var job: Job
        val engine = RecordingEngine(onApply = { job.cancel() })
        try {
            job = launch(start = CoroutineStart.LAZY) {
                PointerRequests.apply(request, store, images, engine)
            }
            job.start()
            withTimeout(10_000) { job.join() }
            assertEquals(1, engine.applies)
            assertEquals(request, store.states.first().lastPointerRequest)
        } finally {
            store.change { original }
        }
    }

    private class RecordingEngine(private val onApply: () -> Unit = {}) : PointerEngine {
        override val available = true
        var applies = 0
        override fun apply(icon: PointerIcon): EngineResult {
            applies++
            onApply()
            return EngineResult.Submitted
        }
        var restores = 0
        override fun restore(): EngineResult {
            restores++
            return EngineResult.Submitted
        }
    }
}
