package com.alroy.pointify.nanosandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CandidateParserTest {
    private val valid = """{"shape":"Arrow","fillRgb":"8b5cf6","outlineRgb":"FFFFFF","sizeDp":24,"strokeDp":1.5,"opacity":0.85}"""

    @Test fun validCandidate() {
        val candidate = CandidateParser.parse(valid)
        assertNotNull(candidate)
        assertEquals("8B5CF6", candidate?.fillRgb)
    }

    @Test fun rejectsMalformedOrOutOfRange() {
        listOf(
            valid.replace("Arrow", "Unknown"),
            valid.replace("8b5cf6", "12345678"),
            valid.replace("24", "65"),
            valid.replace("24", "NaN"),
            valid.replace("24", "1e999"),
            valid.replace("24", "\"24\""),
            valid.replace("1.5", "-1"),
            valid.replace("0.85", "0"),
            valid.dropLast(1),
            valid + " trailing",
            valid.dropLast(1) + ",\"shape\":\"Dot\"}",
            valid.dropLast(1) + ",\"image\":null}",
            valid.dropLast(1) + ",}",
            valid.replace("\"shape\":\"Arrow\",", ""),
            " ".repeat(1025) + valid,
        ).forEach { assertNull(it, CandidateParser.parse(it)) }
    }
}
