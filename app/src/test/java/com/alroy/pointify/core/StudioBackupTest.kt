package com.alroy.pointify.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioBackupTest {
    private val image = "bf86aa8f-df54-4c16-8d80-61befd6a2d23"
    private val draftImage = "60dd5214-41fa-43ff-96f6-b8285ed8b24f"
    private val profile = SavedPointer(
        "d2498b10-11b1-4a4f-81b1-6c6855cb841a",
        "My pointer",
        PointerDesign(imageId = image)
    )

    @Test
    fun captureIncludesOnlySavedImageReferencesAndKnownFavorites() {
        val capture = StudioBackups.capture(
            StudioState(
                saved = listOf(profile),
                favorites = setOf(profile.id, "glacier", "orphan"),
                draft = PointerDesign(imageId = draftImage),
                lastPointerRequest = PointerRequest(PointerDesign(imageId = draftImage), 2f),
                customColors = listOf(0xff138419.toInt())
            )
        )

        assertEquals(setOf(profile.id, "glacier"), capture.favorites)
        assertEquals(setOf(image), capture.linkedImageIds)
        assertEquals(listOf(0xff138419.toInt()), capture.settings.personalColors)
    }

    @Test
    fun preflightKeepsCurrentDesignsAndOffersSettingsSeparately() {
        val capture = StudioBackups.capture(
            StudioState(saved = listOf(profile), favorites = setOf(profile.id))
        )
        val current = StudioState(favorites = setOf("glacier"), remouseOnBoot = true)
        val result = StudioBackups.preflight(capture, current, setOf(image))

        assertTrue(result is StudioBackupPreflight.Ready)
        val ready = result as StudioBackupPreflight.Ready
        assertEquals(listOf(profile), ready.newDesigns)
        assertEquals(setOf(profile.id), ready.favoritesToAdd)
        assertEquals(setOf("glacier"), current.favorites)
        assertNull(current.lastPointerRequest)
        assertTrue(current.remouseOnBoot)
    }

    @Test
    fun preflightRejectsMissingOrUnlinkedImageAndLeavesCurrentStateUnchanged() {
        val capture = StudioBackups.capture(StudioState(saved = listOf(profile)))
        val current = StudioState()

        assertEquals(
            StudioBackupPreflight.Rejected(StudioBackupError.MissingImage),
            StudioBackups.preflight(capture, current, setOf(draftImage))
        )
        assertEquals(
            StudioBackupPreflight.Rejected(StudioBackupError.InvalidImageReferences),
            StudioBackups.preflight(
                capture.copy(linkedImageIds = setOf(image, draftImage)),
                current,
                setOf(image)
            )
        )
        assertTrue(current.saved.isEmpty())
    }

    @Test
    fun preflightRejectsConflictsRatherThanReplacingAnExistingDesign() {
        val capture = StudioBackups.capture(StudioState(saved = listOf(profile)))
        val current = StudioState(saved = listOf(profile.copy(name = "Edited after backup")))

        assertEquals(
            StudioBackupPreflight.Rejected(StudioBackupError.ConflictingDesign),
            StudioBackups.preflight(capture, current, setOf(image))
        )
        assertEquals("Edited after backup", current.saved.single().name)
    }

    @Test
    fun preflightRejectsInvalidVersionDesignFavoriteAndSettings() {
        val capture = StudioBackups.capture(StudioState(saved = listOf(profile)))
        val cases = listOf(
            capture.copy(version = Int.MAX_VALUE) to StudioBackupError.UnsupportedVersion,
            capture.copy(saved = listOf(profile, profile)) to StudioBackupError.DuplicateDesign,
            capture.copy(favorites = setOf("orphan")) to StudioBackupError.InvalidFavorite,
            capture.copy(
                settings = capture.settings.copy(appearance = Appearance(textScale = Float.NaN))
            ) to
                StudioBackupError.InvalidSettings,
            capture.copy(
                saved = listOf(profile.copy(design = profile.design.copy(sizeDp = Float.NaN)))
            ) to
                StudioBackupError.InvalidDesign
        )

        cases.forEach { (backup, cause) ->
            assertEquals(
                StudioBackupPreflight.Rejected(cause),
                StudioBackups.preflight(backup, StudioState(), setOf(image))
            )
        }
    }
}
