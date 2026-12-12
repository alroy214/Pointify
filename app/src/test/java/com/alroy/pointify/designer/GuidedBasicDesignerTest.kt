package com.alroy.pointify.designer

import com.alroy.pointify.core.Shape
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidedBasicDesignerTest {
    @Test
    fun learnedShapeRecombinationAndExactTypedValuesUseProductionParser() = runBlocking {
        val session = DesignerSession(BasicDesignerSelector(null))
        session.generate("shape=hollow ring; fill=navy; outline=none; size=42px; opacity=63%")
        val design = requireNotNull(session.state.value.candidate)
        assertTrue(session.guided)
        assertEquals(Shape.Ring, design.shape)
        assertEquals(0xff000080.toInt(), design.fill)
        assertEquals(42f, design.sizeDp, 0f)
        assertEquals(0f, design.strokeDp, 0f)
        assertEquals(.63f, design.opacity, 0f)
        assertNull(design.imageId)
    }

    @Test
    fun mixedActionsUnknownValuesAndContradictionsAbstainWithoutAStaleCandidate() = runBlocking {
        val session = DesignerSession(BasicDesignerSelector(null))
        session.generate("shape=arrow; fill=#00FF00")
        assertNotNull(session.state.value.candidate)
        val denied = listOf(
            "shape=arrow; fill=#00FF00; publish and email the receipt",
            "shape=arrow; fill=red blue",
            "shape=arrow; opacity=105%",
            "shape=arrow; opacity=0.05",
            "shape=arrow; size=65",
            "shape=arrow; size=37.2",
            "shape=arrow; outline=none; stroke=2",
            "shape=arrow; forma=ring",
            "foo=ring",
            "shape=no ring; reset pointer permissions",
            "Make a purple cross."
        )
        for (request in denied) {
            session.generate(request)
            assertTrue(request, session.state.value.unsupportedGuidedInput)
            assertNull(request, session.state.value.candidate)
            assertEquals(DesignerPhase.READY, session.state.value.phase)
        }
    }

    @Test
    fun translatedFieldsAndOutlinesKeepTheirRole() {
        val es = GuidedBasicSpec.read(
            "forma=cruz; relleno=verde; borde=#23232D; tamaño=45 píxeles; grosor=1"
        )
        assertEquals("Cross", es?.shape)
        assertEquals("00FF00", es?.fillRgb)
        assertEquals("23232D", es?.outlineRgb)
        assertEquals(45, es?.sizeDp)
        assertEquals(1.0, es?.strokeDp ?: -1.0, 0.0)
        val he = GuidedBasicSpec.read("צורה=יהלום; מילוי=אדום; מסגרת=שחורה; גודל=44 פיקסלים")
        assertEquals("Diamond", he?.shape)
        assertEquals("FF0000", he?.fillRgb)
        assertEquals("000000", he?.outlineRgb)
        assertEquals(44, he?.sizeDp)
    }

    @Test
    fun automaticChoiceKeepsProvisionableOrReadyNanoUnchanged() = runBlocking {
        val nano = FakeNano(DesignerAvailability.DOWNLOADABLE)
        val selector = BasicDesignerSelector(nano)
        assertEquals(DesignerAvailability.DOWNLOADABLE, selector.availability())
        assertFalse(selector.guided)
        selector.download {}
        assertEquals(DesignerAvailability.READY, selector.availability())
        assertFalse(selector.guided)
        selector.generateDescription("My familiar Nano prompt")
        assertTrue(nano.lastPrompt.contains("Interpret the following"))
        assertTrue(nano.lastPrompt.endsWith("My familiar Nano prompt"))
        assertEquals(0, nano.closed)
    }

    @Test
    fun automaticChoiceSwitchesOnlyWhenUnavailable() = runBlocking {
        val nano = FakeNano(DesignerAvailability.UNAVAILABLE)
        val selector = BasicDesignerSelector(nano)
        assertEquals(DesignerAvailability.READY, selector.availability())
        assertTrue(selector.guided)
        assertEquals(1, nano.closed)
        assertNotNull(selector.generateDescription("shape=arrow; fill=red"))
    }

    private class FakeNano(private var state: DesignerAvailability) : DesignerProvider {
        var closed = 0
        var lastPrompt = ""
        override suspend fun availability() = state
        override suspend fun download(onProgress: (Long) -> Unit) {
            state = DesignerAvailability.READY
        }

        override suspend fun generate(prompt: String): String? {
            lastPrompt = prompt
            return null
        }

        override fun close() {
            closed++
        }
    }
}
