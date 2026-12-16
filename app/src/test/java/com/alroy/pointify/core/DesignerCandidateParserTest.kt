package com.alroy.pointify.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DesignerCandidateParserTest {
    private val valid = """
        {"shape":"Arrow","fillRgb":"FF0000","outlineRgb":"FFFFFF",
        "sizeDp":32,"strokeDp":2,"opacity":0.9}
    """.trimIndent()

    @Test
    fun mapsValidResponseToIndependentDesign() {
        val expected = PointerDesign(
            shape = Shape.Arrow,
            fill = 0xffff0000.toInt(),
            outline = 0xffffffff.toInt(),
            sizeDp = 32f,
            strokeDp = 2f,
            opacity = .9f
        )
        assertEquals(expected, DesignerCandidateParser.parse(valid))
        val ring = DesignerCandidateParser.parse(valid.replace("Arrow", "Ring"))
        assertEquals(Shape.Ring.tipX, ring?.hotspotX)
        assertEquals(Shape.Ring.tipY, ring?.hotspotY)
        assertNull(ring?.imageId)
    }

    @Test
    fun rejectsInvalidUntrustedResponses() {
        listOf(
            valid.replace("Arrow", "Unknown"),
            valid.replace("FF0000", "FFFFFFFF"),
            valid.replace("32", "64.000001"),
            valid.replace("32", "1e999"),
            valid.replace("32", "\"32\""),
            valid.replace("0.9", "0.099999999"),
            valid.dropLast(1),
            valid + " trailing",
            valid.dropLast(1) + ",\"shape\":\"Dot\"}",
            valid.dropLast(1) + ",\"image\":null}",
            valid.dropLast(1) + ",}",
            " ".repeat(1025) + valid
        ).forEach { assertNull(it, DesignerCandidateParser.parse(it)) }
    }
}
