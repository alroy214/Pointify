package com.alroy.pointify

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertImageFavoritesTest {
    @Test
    fun exactPrivateCopyPersistsAndRemovesWithoutACommunityConnection() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, UUID.randomUUID().toString())
        val bytes = ByteArrayOutputStream().use { stream ->
            val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            try {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                stream.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            "%02x".format(it)
        }
        val key = ExpertImageFavoriteKey("a".repeat(64), digest)
        try {
            val initial = ExpertImageFavorites(dir)
            initial.add(key, bytes)
            initial.add(key, bytes)
            val reopened = ExpertImageFavorites(dir)
            assertEquals(listOf(key), reopened.list())
            assertArrayEquals(bytes, reopened.read(key))
            val wrong = key.copy(digest = "b".repeat(64))
            assertTrue(runCatching { reopened.add(wrong, bytes) }.isFailure)
            assertEquals(listOf(key), reopened.list())
            reopened.remove(key)
            assertTrue(ExpertImageFavorites(dir).list().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
