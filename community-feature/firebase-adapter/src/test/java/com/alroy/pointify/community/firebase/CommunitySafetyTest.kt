package com.alroy.pointify.community.firebase

import java.nio.ByteBuffer
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

class CommunitySafetyTest {
    @Test fun cacheExpiresEvictsAndClears() {
        var time = 0L
        val cache = DisplayNameCache(2,100) { time }
        cache.put("a","Alice"); cache.put("b","Bob")
        assertEquals("Alice",cache.get("a"))
        cache.put("c","Carol")
        assertNull(cache.get("b"))
        time = 100
        assertNull(cache.get("a"))
        cache.put("d","Dan"); cache.clear()
        assertNull(cache.get("d"))
    }
    private fun chunk(type: String, payload: ByteArray): ByteArray {
        val data = type.toByteArray(Charsets.US_ASCII)+payload
        val crc = CRC32().apply { update(data) }.value.toInt()
        return ByteBuffer.allocate(12+payload.size).putInt(payload.size).put(data).putInt(crc).array()
    }
    private fun png(width: Int = 1, extra: ByteArray = byteArrayOf()): ByteArray =
        byteArrayOf(-119,80,78,71,13,10,26,10) +
            chunk("IHDR",ByteBuffer.allocate(13).putInt(width).putInt(1).put(byteArrayOf(8,6,0,0,0)).array()) +
            extra + chunk("IDAT",byteArrayOf(1)) + chunk("IEND",byteArrayOf())
    @Test fun validatesStructureBeforeDecode() {
        CommunityPng.validateStructure(png())
        for (bytes in listOf(png(513),png(extra=chunk("acTL",ByteArray(8))),png()+byteArrayOf(1),
            png().copyOf(30),png().also { it[20]=2 },ByteArray(51201))) {
            assertThrows(IllegalArgumentException::class.java) { CommunityPng.validateStructure(bytes) }
        }
    }
}
