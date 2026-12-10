package com.alroy.pointify.designer

import java.io.EOFException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExpertSpritePackTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun verifiesCompletedSystemStageAgainstPinnedDigest() = runBlocking {
        val stage = folder.newFile()
        ExpertSpritePack.writeVerified(
            stage,
            "abc".byteInputStream(),
            3,
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        )
        assertEquals("abc", stage.readText())
    }

    @Test
    fun rejectsDigestMismatchInCompletedSystemStage() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                ExpertSpritePack.writeVerified(
                    folder.newFile(),
                    "xyz".byteInputStream(),
                    3,
                    "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
                )
            }
        }
    }

    @Test
    fun derivesDigestAndTracksProgress() = runBlocking {
        val offsets = mutableListOf<Long>()
        val input = "abc".byteInputStream()
        val result = ExpertSpritePack.digestBytes(input, 3, null, offsets::add)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", result)
        assertEquals(listOf(3L), offsets)
    }

    @Test
    fun rejectsShortAndOversizedBody() {
        assertThrows(EOFException::class.java) {
            runBlocking { ExpertSpritePack.digestBytes("abc".byteInputStream(), 4, null) {} }
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { ExpertSpritePack.digestBytes("abc".byteInputStream(), 2, null) {} }
        }
    }

    @Test
    fun redirectsMayGoOnlyToTheExactApprovedTlsHost() {
        assertEquals(
            "us.aws.cdn.hf.co",
            ExpertSpritePack.redirect("https://us.aws.cdn.hf.co/model?token=x").host
        )
        for (url in listOf(
            "http://us.aws.cdn.hf.co/model",
            "https://user@us.aws.cdn.hf.co/model",
            "https://us.aws.cdn.hf.co:8888/model",
            "https://us.aws.cdn.hf.co.other.org/model",
            "https://other.org/model"
        )) {
            assertThrows(IllegalArgumentException::class.java) { ExpertSpritePack.redirect(url) }
        }
    }
}
