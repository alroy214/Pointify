package com.alroy.pointify.designer

import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExpertModelPackTest {
    @get:Rule
    val folders = TemporaryFolder()

    @Test
    fun missingPackNeverInvokesTheNativeRuntime() = runBlocking {
        val directory = folders.newFolder()
        var invoked = false
        val backend = PackedExpertRasterBackend(directory) { _, _ ->
            invoked = true
            byteArrayOf(1)
        }
        assertNull(backend.generate("Dragon"))
        assertFalse(invoked)
    }

    @Test
    fun correctlySizedButCorruptAlphaPackIsNotAccepted() = runBlocking {
        val directory = folders.newFolder()
        RandomAccessFile(File(directory, "u2netp.onnx"), "rw").use { it.setLength(4_574_861) }
        assertNull(ExpertModelPack.verify(directory))
    }
}
