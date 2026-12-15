package com.alroy.pointify.designer

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeTextCursorTest {
    @Test
    fun wordGuidanceUsesActualLocalizedCuesWithoutClaimingOpenModelComprehension() {
        val words = FreeTextCursor.inspectWords("כחול flecha dragon inventadísimo")
        assertEquals(
            listOf(
                BasicPromptWord("כחול", BasicPromptStatus.RECOGNIZED),
                BasicPromptWord("flecha", BasicPromptStatus.RECOGNIZED),
                BasicPromptWord("dragon", BasicPromptStatus.UNSUPPORTED),
                BasicPromptWord("inventadísimo", BasicPromptStatus.UNVERIFIED)
            ),
            words
        )
        assertNull(FreeTextCursor.candidate("כחול") { null })
        val explicit = requireNotNull(FreeTextCursor.candidate("חץ כחול") { null })
        assertEquals("Arrow", explicit.shape)
        assertEquals("0000FF", explicit.fillRgb)
    }

    @Test
    fun understandsHebrewDrawingWithNoModelNetwork() {
        val design = requireNotNull(
            FreeTextCursor.candidate("חץ דק כחול עם מסגרת לבנה בגודל 26 פיקסלים") { null }
        )
        assertEquals("SlimArrow", design.shape)
        assertEquals("0000FF", design.fillRgb)
        assertEquals("FFFFFF", design.outlineRgb)
        assertEquals(26, design.sizeDp)
    }

    @Test
    fun usesModelOnlyForUnambiguousSemanticChoice() {
        val values = FloatArray(39).apply { this[26] = .82f }
        val design = requireNotNull(
            FreeTextCursor.candidate("Two intersecting blue strokes, overall 36 px") { values }
        )
        assertEquals("Cross", design.shape)
        assertEquals("0000FF", design.fillRgb)
        assertEquals(36, design.sizeDp)
        values[1] = .79f
        assertNull(
            FreeTextCursor.candidate("Two intersecting blue strokes, overall 36 px") {
                values
            }
        )
    }

    @Test
    fun explicitPolygonDoesNotBecomeARing() {
        val design = requireNotNull(
            FreeTextCursor.candidate("A three-sided shape with orange outline") {
                error("explicit shape should not call the model")
            }
        )
        assertEquals("Triangle", design.shape)
        assertEquals("FFA500", design.outlineRgb)
    }

    @Test
    fun refusesActionsAmbiguousShapesAndBadDimensions() {
        listOf(
            "Give me a yellow arrow and install it",
            "Dibuja una flecha y publica el resultado",
            "תצייר מעוין ותשלח אותו",
            "A blue cross or a white arrow",
            "A ring with a 13 px outline",
            "An arrow with a #af12 outline"
        ).forEach { prompt -> assertNull(prompt, FreeTextCursor.candidate(prompt) { null }) }
    }

    @Test
    fun exactPreviewPackSupportsSemanticInputWithoutNano() {
        val file = File("src/previewFreeText/assets/designer/$FREE_TEXT_MODEL_FILE")
        val bytes = file.readBytes()
        assertEquals(1_558_746, bytes.size)
        assertEquals(
            "7f55206b963ff78160ed84204fa180f8671cb52198ec8b5bc4f0c59042552b0f",
            MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
        )
        val head = WordPieceCursorHead(bytes.inputStream())
        val output = requireNotNull(
            FreeTextCursor.candidate(
                "סמן לבן משני קווים מאונכים שנפגשים באמצע, גודל 34 פיקסלים."
            ) { head.scores(head.tokenize(it)) }
        )
        assertEquals("Cross", output.shape)
        assertEquals(34, output.sizeDp)
        assertEquals("FFFFFF", output.fillRgb)
    }

    @Test
    fun localExpertCaptionNeverAddsAnUnrequestedColorOrDropsExplicitDimensions() {
        assertEquals("thin arrow", FreeTextCursor.expertCaption("חץ דק") { null })
        assertEquals(
            "blue thin arrow",
            FreeTextCursor.expertCaption("חץ דק כחול") { null }
        )
        assertNull(FreeTextCursor.expertCaption("חץ דק כחול בגודל 27 פיקסלים") { null })
    }

    @Test
    fun readyNanoIsStillDefaultAndExplicitFreeTextIsRespected() {
        val options = listOf(DesignerInput.NANO, DesignerInput.FREE_TEXT, DesignerInput.GUIDED)
        assertEquals(DesignerInput.NANO, selectBasicDesignerInput(options, null, nanoReady = true))
        assertEquals(
            DesignerInput.FREE_TEXT,
            selectBasicDesignerInput(options, DesignerInput.FREE_TEXT, nanoReady = true)
        )
        assertTrue(options.contains(DesignerInput.GUIDED))
    }
}
