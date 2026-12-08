package com.alroy.pointify.nanosandbox

import org.junit.Assert.*
import org.junit.Test

class VectorDesignParserTest {
    private val rocket = """
        V1 32 48 0
        F 202030 M 48 0 Q 80 24 70 64 L 48 90 L 26 64 Q 16 24 48 0 Z
        F EEEEEE M 48 12 Q 65 30 60 56 L 36 56 Q 31 30 48 12 Z
        F FF6633 M 37 68 L 59 68 L 48 96 Z
    """.trimIndent()
    private val triangle = "V1 24 0 96\nF FF0000 M 0 0 L 96 0 L 0 96 Z"

    @Test fun acceptsLayeredCurvedRocket() {
        val design = requireNotNull(VectorDesignParser.parse(rocket))
        assertEquals(3, design.layers.size)
        assertEquals(32, design.sizeDp)
        assertEquals(48, design.hotspotX)
        assertTrue(design.layers[0].commands.any { it is VectorCommand.Quad })
    }

    @Test fun acceptsCubicAndMultipleClosedContours() {
        val design = requireNotNull(VectorDesignParser.parse("V1 32 0 0\nF 123abc M 0 0 C 0 40 20 60 40 40 L 60 0 Z M 20 10 L 30 10 L 25 20 Z"))
        assertEquals(0x123abc, design.layers.single().rgb)
        assertEquals(2, design.layers.single().commands.count { it == VectorCommand.Close })
    }

    @Test fun rejectsMalformedUnsafeOrDegeneratePaths() {
        listOf(
            "", triangle + "\n<script>", triangle.replace("V1", "V2"),
            triangle.replace("24", "65"), triangle.replace("0 96\n", "0 97\n"),
            triangle.replace("FF0000", "#FF0000"), triangle.replace("96 0", "97 0"),
            triangle.replace("96 0", "-1 0"), triangle.replace("96 0", "NaN 0"),
            triangle.replace("L 96 0", "A 96 0"), triangle.replace("L 96 0", "L 96"),
            triangle.dropLast(2), triangle.replace("M 0 0", "L 0 0"),
            triangle.replace("L 96 0", "M 96 0"), triangle.replace("L 0 96", "L 48 0"),
            triangle + " Z", triangle + "\n" + rocket.lines().drop(1).joinToString("\n"),
            "V1 32 0 0\nF FF0000 M 0 0 " + "L 96 0 L 0 96 ".repeat(12) + "Z",
            " ".repeat(769) + triangle, triangle.replace("96 0", "999 0"),
        ).forEach { assertNull(it, VectorDesignParser.parse(it)) }
    }

    @Test fun acceptsBoundaryCoordinatesAndSize() {
        assertNotNull(VectorDesignParser.parse(triangle.replace("24", "16")))
        assertNotNull(VectorDesignParser.parse(triangle.replace("24", "64")))
    }
}
