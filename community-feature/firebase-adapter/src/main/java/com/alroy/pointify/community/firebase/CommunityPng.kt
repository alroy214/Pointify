package com.alroy.pointify.community.firebase

import android.graphics.BitmapFactory
import java.nio.ByteBuffer
import java.util.zip.CRC32

/** Reject oversized, malformed and animated PNGs before allocating a decoded bitmap. */
internal object CommunityPng {
    private val signature = byteArrayOf(-119,80,78,71,13,10,26,10)
    fun validateStructure(bytes: ByteArray) {
        require(bytes.size in 45..51200 && bytes.copyOfRange(0,8).contentEquals(signature))
        val buffer = ByteBuffer.wrap(bytes)
        buffer.position(8)
        var header = false
        var data = false
        var ended = false
        while (buffer.remaining() >= 12 && !ended) {
            val length = buffer.int
            require(length >= 0 && length <= buffer.remaining()-8)
            val start = buffer.position()
            val type = ByteArray(4).also { buffer.get(it) }.toString(Charsets.US_ASCII)
            require(type.length == 4 && type.all { it in 'A'..'Z' || it in 'a'..'z' })
            require(type !in setOf("acTL","fcTL","fdAT"))
            require(header || type == "IHDR")
            if (type == "IHDR") {
                require(!header && length == 13)
                val width = buffer.int
                val height = buffer.int
                require(width in 1..512 && height in 1..512)
                header = true
            }
            if (type == "IDAT") data = true
            if (type == "IEND") { require(length == 0 && data); ended = true }
            buffer.position(start+4+length)
            val expected = buffer.int.toLong() and 0xffffffffL
            val crc = CRC32().apply { update(bytes,start,4+length) }.value
            require(expected == crc)
        }
        require(header && data && ended && !buffer.hasRemaining())
    }
    fun validateDecoded(bytes: ByteArray) {
        validateStructure(bytes)
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size)) { "Invalid PNG" }
        try {
            require(bitmap.width in 1..512 && bitmap.height in 1..512)
            var visible = false
            for (y in 0 until bitmap.height) {
                for (x in 0 until bitmap.width) {
                    if ((bitmap.getPixel(x,y) ushr 24) != 0) { visible = true; break }
                }
                if (visible) break
            }
            require(visible) { "Empty pointer image" }
        } finally { bitmap.recycle() }
    }
}
