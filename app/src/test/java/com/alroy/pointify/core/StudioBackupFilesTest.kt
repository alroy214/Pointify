package com.alroy.pointify.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioBackupFilesTest {
    private val sourceImage = "bf86aa8f-df54-4c16-8d80-61befd6a2d23"
    private val secondImage = "fba8b712-3583-4a57-8c5a-436004037e86"
    private val imageBytes = byteArrayOf(7, 2, 0, 1)
    private val profile = SavedPointer(
        "d2498b10-11b1-4a4f-81b1-6c6855cb841a",
        "My saved pointer",
        PointerDesign(imageId = sourceImage, externalScaleOverride = 1.5f)
    )

    @Test
    fun roundTripPreservesSavedDataAndAppearance() {
        val snapshot = sample()
        val decoded = StudioBackupFiles.read(ByteArrayInputStream(encoded(snapshot)))
        assertEquals(snapshot, decoded.metadata)
        assertEquals(StudioBackups.LEGACY_VERSION, decoded.metadata.version)
        assertNull(decoded.metadata.saved.single().design.expertRecipe)
        assertArrayEquals(imageBytes, decoded.images.getValue(sourceImage))
    }

    @Test
    fun originalExpertRecipeSurvivesArchiveAndRestoredImageRemapping() = runBlocking {
        val hash = MessageDigest.getInstance("SHA-256").digest(imageBytes)
            .joinToString("") { "%02x".format(it) }
        val recipe = RetainedExpertRecipe(sourceImage, hash, 42L, listOf(3L) + List(11) { 0L })
        val expert = profile.copy(design = profile.design.copy(expertRecipe = recipe))
        val snapshot = StudioBackups.capture(StudioState(saved = listOf(expert)))
        val legacyV2 = snapshot.copy(version = StudioBackups.RECIPE_VERSION)
        val migrated = StudioBackupFiles.read(ByteArrayInputStream(encoded(legacyV2)))
        assertEquals(recipe, migrated.metadata.saved.single().design.expertRecipe)
        val restored = StudioBackupFiles.read(ByteArrayInputStream(encoded(snapshot)))
        assertEquals(StudioBackups.VERSION, restored.metadata.version)
        assertEquals(recipe, restored.metadata.saved.single().design.expertRecipe)
        var state = StudioState()
        restoreStudioBackup(
            restored,
            restoreAppearance = false,
            stageImage = { secondImage },
            discardImage = { error("Successful restore keeps staged image") },
            rebindRecipe = { record, _, id ->
                record.copy(imageId = id, rasterSha256 = "b".repeat(64))
            },
            commit = { state = it(state) }
        )
        val rebound = recipe.copy(imageId = secondImage, rasterSha256 = "b".repeat(64))
        assertEquals(rebound, state.saved.single().design.expertRecipe)
        assertEquals(recipe.rasterSha256, rebound.originalRasterSha256)
        assertEquals(expert.id, state.saved.single().id)
    }

    @Test
    fun mismatchedRasterCannotBeExportedAsAnExpertRecipe() {
        val recipe = RetainedExpertRecipe(
            sourceImage,
            "a".repeat(64),
            42L,
            listOf(3L) + List(11) { 0L }
        )
        val expert = profile.copy(design = profile.design.copy(expertRecipe = recipe))
        val snapshot = StudioBackups.capture(StudioState(saved = listOf(expert)))
        assertThrows(IllegalArgumentException::class.java) { encoded(snapshot) }
    }

    @Test
    fun rejectsTamperedTruncatedAndOversizedFiles() {
        val bytes = encoded(sample())
        val changed = bytes.clone()
        changed[4] = 42
        listOf(changed, bytes.copyOf(bytes.size - 1), ByteArray(16 * 1024 * 1024 + 1)).forEach {
            assertThrows(IllegalArgumentException::class.java) {
                StudioBackupFiles.read(ByteArrayInputStream(it))
            }
        }
    }

    @Test
    fun restoreCopiesConflictsRemapsFavoritesAndLeavesLiveStateUntouched() = runBlocking {
        val before = StudioState(
            saved = listOf(profile.copy(name = "Local edit")),
            favorites = setOf("paper"),
            lastPointerRequest = PointerRequest(PointerDesign(), 2f),
            remouseOnBoot = true
        )
        var current = before
        restoreStudioBackup(
            StudioBackupArchive(sample(), mapOf(sourceImage to imageBytes)),
            restoreAppearance = false,
            stageImage = { "local-new-image" },
            discardImage = { error("Successful restore should keep staged images") },
            commit = { current = it(current) }
        )
        assertEquals(before.saved.first(), current.saved.first())
        val imported = current.saved.last()
        assertNotEquals(profile.id, imported.id)
        assertEquals("local-new-image", imported.design.imageId)
        assertEquals(setOf("paper", "glacier", imported.id), current.favorites)
        assertEquals(before.theme, current.theme)
        assertEquals(before.lastPointerRequest, current.lastPointerRequest)
        assertTrue(current.remouseOnBoot)
    }

    @Test
    fun appearanceRequiresSeparateChoiceAndPreservesCurrentColors() = runBlocking {
        var current = StudioState(customColors = listOf(0xff113355.toInt()))
        restoreStudioBackup(
            StudioBackupArchive(sample(), mapOf(sourceImage to imageBytes)),
            restoreAppearance = true,
            stageImage = { "local-new-image" },
            discardImage = { error("Successful restore should keep staged images") },
            commit = { current = it(current) }
        )
        assertEquals(ThemeMode.Dark, current.theme)
        assertEquals(Appearance(compact = true), current.appearance)
        assertEquals(listOf(0xff113355.toInt(), 0xff552211.toInt()), current.customColors)
    }

    @Test
    fun failedSecondImageRollsBackStagingWithoutCommitting() {
        val metadata = StudioBackups.capture(
            StudioState(
                saved = listOf(
                    profile,
                    profile.copy(
                        id = "e9521022-9fd4-488f-a68b-47a0c1530119",
                        design = profile.design.copy(imageId = secondImage)
                    )
                )
            )
        )
        val archived = StudioBackupArchive(
            metadata,
            mapOf(sourceImage to imageBytes, secondImage to byteArrayOf(1))
        )
        verifyFailedRestore(archived, stageImage = {
            if (it.size >
                1
            ) {
                "staged"
            } else {
                error("Bad image")
            }
        })
    }

    @Test
    fun failedCommitRollsBackStaging() {
        val archived = StudioBackupArchive(sample(), mapOf(sourceImage to imageBytes))
        verifyFailedRestore(archived, stageImage = { "staged" })
    }

    private fun verifyFailedRestore(
        archive: StudioBackupArchive,
        stageImage: (ByteArray) -> String
    ) {
        val removed = mutableListOf<String>()
        var commits = 0
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                restoreStudioBackup(
                    archive,
                    restoreAppearance = false,
                    stageImage = stageImage,
                    discardImage = { removed.add(it) },
                    commit = {
                        commits++
                        error("Store write failed")
                    }
                )
            }
        }
        assertEquals(listOf("staged"), removed)
        assertEquals(if (archive.images.size > 1) 0 else 1, commits)
    }

    private fun sample() = StudioBackups.capture(
        StudioState(
            saved = listOf(profile),
            favorites = setOf(profile.id, "glacier"),
            theme = ThemeMode.Dark,
            appearance = Appearance(compact = true),
            customColors = listOf(0xff552211.toInt())
        )
    )

    private fun encoded(metadata: StudioBackup): ByteArray = ByteArrayOutputStream().apply {
        StudioBackupFiles.write(this, metadata) { imageBytes }
    }.toByteArray()
}
