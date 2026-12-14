package com.alroy.pointify.engine

import java.io.InputStream

/** Bounded GIF87a/89a parser, with a transparent cursor canvas. No native decoder dependency. */
internal object CursorGif {
    const val MIN_DELAY_MS = 125L // At most eight native submissions/second.
    private const val MAX_BYTES = 256 * 1024
    private const val MAX_DIMENSION = 128
    private const val MAX_FRAMES = 24
    private const val MAX_DELAY_MS = 2_000L
    private const val MAX_CYCLE_MS = 12_000L
    private const val MIN_FILE_BYTES = 14
    private const val SIGNATURE_BYTES = 6
    private const val TRAILER = 0x3b
    private const val EXTENSION = 0x21
    private const val IMAGE = 0x2c
    private const val CONTROL_EXTENSION = 0xf9
    private const val PLAIN_TEXT_EXTENSION = 0x01
    private const val CONTROL_BYTES = 4
    private const val CENTISECOND_MS = 10L
    private const val DISPOSAL_SHIFT = 2
    private const val THREE_BIT_MASK = 7
    private const val RESTORE_BACKGROUND = 2
    private const val RESTORE_PREVIOUS = 3
    private const val NO_TRANSPARENT_INDEX = -1
    private const val INTERLACED = 0x40
    private const val HAS_PALETTE = 0x80
    private const val BYTE_BITS = 8
    private const val BYTE_MASK = 0xff
    private const val RED_SHIFT = 16
    private const val ALPHA_SHIFT = 24
    private const val MAX_LZW_BITS = 12
    private const val MIN_LZW_BITS = 2
    private const val LZW_CAPACITY = 1 shl MAX_LZW_BITS

    private data class Control(
        val delay: Long = 0,
        val disposal: Int = 0,
        val transparent: Int = NO_TRANSPARENT_INDEX
    )
    private data class Rect(val left: Int, val top: Int, val width: Int, val height: Int)
    data class Frame(val pixels: IntArray, val delayMs: Long)
    data class Clip(
        val width: Int,
        val height: Int,
        val frames: List<Frame>,
        val encodedFrameCount: Int,
        val encodedCycleMs: Long,
        val exactTiming: Boolean
    )

    fun decode(input: InputStream): Clip {
        val buffer = ByteArray(MAX_BYTES + 1)
        var read = 0
        while (read < buffer.size) {
            val added = input.read(buffer, read, buffer.size - read)
            if (added < 0) break
            require(added > 0) { "GIF stream stalled" }
            read += added
        }
        require(read in MIN_FILE_BYTES..MAX_BYTES) { "GIF must fit in 256 KiB" }
        val reader = Reader(buffer.copyOf(read))
        val signature =
            String(ByteArray(SIGNATURE_BYTES) { reader.byte().toByte() }, Charsets.US_ASCII)
        require(signature in setOf("GIF87a", "GIF89a"))
        return Animation(reader).decode()
    }

    private class Animation(private val reader: Reader) {
        private val width = reader.short()
        private val height = reader.short()
        init {
            require(width in 1..MAX_DIMENSION && height in 1..MAX_DIMENSION) {
                "GIF exceeds 128 pixels"
            }
        }
        private val flags = reader.byte()
        private val background = reader.byte()
        init {
            reader.byte() // Pixel aspect ratio does not affect pointer geometry.
        }
        private val global = reader.palette(flags)
        private val canvas = IntArray(width * height)
        private val frames = mutableListOf<Frame>()
        private var control = Control()
        private var decodedCount = 0
        private var duration = 0L
        private var encodedDuration = 0L
        private var exactTiming = true

        fun decode(): Clip {
            while (true) {
                when (reader.byte()) {
                    TRAILER -> {
                        require(reader.done() && frames.size >= 2) {
                            "GIF needs two distinct visible frames"
                        }
                        return Clip(
                            width,
                            height,
                            frames,
                            decodedCount,
                            encodedDuration,
                            exactTiming
                        )
                    }
                    EXTENSION -> readExtension()
                    IMAGE -> readImage()
                    else -> error("Invalid GIF block")
                }
            }
        }

        private fun readExtension() {
            when (reader.byte()) {
                CONTROL_EXTENSION -> control = readControl(reader)
                PLAIN_TEXT_EXTENSION -> error("GIF plain-text rendering is unsupported")
                else -> reader.blocks()
            }
        }

        private fun readImage() {
            require(++decodedCount <= MAX_FRAMES) { "GIF exceeds 24 frames" }
            val rect = Rect(reader.short(), reader.short(), reader.short(), reader.short())
            require(
                rect.width > 0 && rect.height > 0 &&
                    rect.left + rect.width <= width && rect.top + rect.height <= height
            )
            val imageFlags = reader.byte()
            val colors = reader.palette(imageFlags) ?: requireNotNull(global)
            val backgroundColor = if (control.transparent >=
                0
            ) {
                0
            } else {
                global?.getOrNull(background) ?: 0
            }
            if (decodedCount == 1) canvas.fill(backgroundColor)
            val previous = if (control.disposal == RESTORE_PREVIOUS) canvas.copyOf() else null
            val bits = reader.byte()
            val indices = lzw(reader.blocks(), bits, rect.width * rect.height)
            compose(rect, colors, indices, rows(rect.height, imageFlags))
            append()
            dispose(rect, previous, backgroundColor)
            control = Control()
        }

        private fun compose(rect: Rect, colors: IntArray, indices: IntArray, rows: List<Int>) {
            var index = 0
            for (row in rows) {
                for (x in rect.left until rect.left + rect.width) {
                    val color = indices[index++]
                    if (color != control.transparent) {
                        canvas[(rect.top + row) * width + x] = colors.getOrNull(color)
                            ?: error("Invalid GIF color index")
                    }
                }
            }
        }

        private fun append() {
            require(canvas.any { it ushr ALPHA_SHIFT != 0 }) { "Invisible cursor frame" }
            val delayMs = control.delay.coerceIn(MIN_DELAY_MS, MAX_DELAY_MS)
            encodedDuration += control.delay
            exactTiming = exactTiming && delayMs == control.delay
            duration += delayMs
            require(duration <= MAX_CYCLE_MS) { "GIF cycle exceeds 12 seconds" }
            val last = frames.lastOrNull()
            if (last != null && last.pixels.contentEquals(canvas)) {
                frames[frames.lastIndex] = last.copy(delayMs = last.delayMs + delayMs)
            } else {
                frames += Frame(canvas.copyOf(), delayMs)
            }
        }

        private fun dispose(rect: Rect, previous: IntArray?, backgroundColor: Int) {
            when (control.disposal) {
                RESTORE_BACKGROUND -> for (y in rect.top until rect.top + rect.height) {
                    val start = y * width + rect.left
                    canvas.fill(backgroundColor, start, start + rect.width)
                }
                RESTORE_PREVIOUS -> requireNotNull(previous).copyInto(canvas)
            }
        }
    }

    private fun readControl(reader: Reader): Control {
        require(reader.byte() == CONTROL_BYTES)
        val options = reader.byte()
        val delay = reader.short() * CENTISECOND_MS
        val transparent = reader.byte()
        val disposal = options shr DISPOSAL_SHIFT and THREE_BIT_MASK
        require(reader.byte() == 0 && disposal <= RESTORE_PREVIOUS)
        return Control(
            delay,
            disposal,
            if (options and 1 !=
                0
            ) {
                transparent
            } else {
                NO_TRANSPARENT_INDEX
            }
        )
    }

    // GIF89a's fixed interlace pass offsets and strides, in wire order.
    @Suppress("MagicNumber")
    private fun rows(height: Int, imageFlags: Int): List<Int> = if (imageFlags and INTERLACED ==
        0
    ) {
        (0 until height).toList()
    } else {
        listOf(0 to 8, 4 to 8, 2 to 4, 1 to 2).flatMap { (start, step) ->
            (start until height step step).toList()
        }
    }

    private class Reader(private val data: ByteArray) {
        private var position = 0
        fun done() = position == data.size
        fun byte(): Int {
            require(position < data.size) { "Truncated GIF" }
            return data[position++].toInt() and BYTE_MASK
        }
        fun short(): Int = byte() or (byte() shl BYTE_BITS)
        fun palette(flags: Int): IntArray? = if (flags and HAS_PALETTE == 0) {
            null
        } else {
            IntArray(MIN_LZW_BITS shl (flags and THREE_BIT_MASK)) {
                (BYTE_MASK shl ALPHA_SHIFT) or (byte() shl RED_SHIFT) or (byte() shl BYTE_BITS) or
                    byte()
            }
        }

        fun blocks(): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            while (true) {
                val size = byte()
                if (size == 0) return out.toByteArray()
                require(position + size <= data.size)
                out.write(data, position, size)
                position += size
            }
        }
    }

    private fun lzw(data: ByteArray, minimum: Int, count: Int): IntArray {
        require(minimum in MIN_LZW_BITS..BYTE_BITS)
        val clear = 1 shl minimum
        val end = clear + 1
        val prefix = IntArray(LZW_CAPACITY)
        val suffix = IntArray(LZW_CAPACITY) { it }
        val stack = IntArray(LZW_CAPACITY)
        val result = IntArray(count)
        var bits = minimum + 1
        var offset = 0
        var next = end + 1
        var previous = -1
        var first = 0
        var size = 0
        while (offset + bits <= data.size * BYTE_BITS) {
            var code = 0
            repeat(bits) { i ->
                val p = offset + i
                code = code or ((data[p / BYTE_BITS].toInt() ushr (p % BYTE_BITS) and 1) shl i)
            }
            offset += bits
            if (code == end) {
                require(size == count) { "Wrong GIF pixel count" }
                return result
            }
            if (code == clear) {
                bits = minimum + 1
                next = end + 1
                previous = -1
                continue
            }
            validateCode(code, next, previous)
            val incoming = code
            var depth = 0
            if (code == next) {
                stack[depth++] = first
                code = previous
            }
            while (code >= clear) {
                checkPrefix(code, end, next, depth)
                stack[depth++] = suffix[code]
                code = prefix[code]
            }
            first = code
            stack[depth++] = first
            require(size + depth <= count)
            while (depth > 0) result[size++] = stack[--depth]
            if (previous >= 0 && next < prefix.size) {
                prefix[next] = previous
                suffix[next++] = first
                if (next == 1 shl bits && bits < MAX_LZW_BITS) bits++
            }
            previous = incoming
        }
        error("GIF missing LZW end marker")
    }
    private fun validateCode(code: Int, next: Int, previous: Int) {
        require(code < next || (code == next && previous >= 0 && next < LZW_CAPACITY))
    }

    private fun checkPrefix(code: Int, end: Int, next: Int, depth: Int) {
        require(code > end && code < next && depth < LZW_CAPACITY - 1)
    }
}

/** Skip late frames rather than queueing native calls. All timestamps use a monotonic clock. */
internal class CursorGifTimeline(private val clip: CursorGif.Clip, private val startedMs: Long) {
    private val durationMs = clip.frames.sumOf { it.delayMs }
    private var lastSentMs: Long? = null
    private var lastOutput: Pair<Int, Int>? = null

    fun next(nowMs: Long, size: Int): Int? {
        val last = lastSentMs
        if (last != null && nowMs - last < CursorGif.MIN_DELAY_MS) return null
        val elapsed = (nowMs - startedMs).coerceAtLeast(0) % durationMs
        val index = frameAt(elapsed)
        return index.takeIf { lastOutput != it to size }
    }

    private fun frameAt(elapsed: Long): Int {
        var remaining = elapsed
        for ((index, frame) in clip.frames.withIndex()) {
            if (remaining < frame.delayMs) return index
            remaining -= frame.delayMs
        }
        error("GIF cycle has no frame at elapsed time")
    }

    fun invalidateOutput() {
        lastOutput = null
    }

    fun submitted(nowMs: Long, frame: Int, size: Int) {
        lastSentMs = nowMs
        lastOutput = frame to size
    }
}
