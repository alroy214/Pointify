package com.alroy.pointify.designer

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExpertPackCleanupTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun clearsOnlyPrivateStagingAndRemovedPacks() {
        val parent = temporary.newFolder("storage")
        val installed = File(parent, "expert-lab-models").apply { mkdir() }
        val saved = File(parent, "saved-cursor.png").apply { writeText("saved") }
        val staging = File(parent, EXPERT_IMPORT_PREFIX + "orphan").apply { mkdir() }
        val tombstone = File(parent, EXPERT_REMOVAL_PREFIX + "tombstone").apply { mkdir() }
        File(staging, "partial-model").writeText("partial")
        File(tombstone, "model").writeText("removed")

        repeat(2) { cleanupExpertStaging(parent) }

        assertFalse(staging.exists())
        assertFalse(tombstone.exists())
        assertTrue(installed.isDirectory)
        assertTrue(saved.isFile)
    }

    @Test
    fun neverDeletesTheTargetOfAStagingSymlink() {
        val parent = temporary.newFolder("storage")
        val outside = temporary.newFolder("outside")
        val preserved = File(outside, "preserved.txt").apply { writeText("keep") }
        val staged = File(parent, EXPERT_IMPORT_PREFIX + "link").toPath()
        try {
            Files.createSymbolicLink(staged, outside.toPath())
        } catch (error: Exception) {
            assumeNoException(error)
        }

        cleanupExpertStaging(parent)

        assertFalse(Files.isSymbolicLink(staged))
        assertTrue(preserved.isFile)
    }
}
