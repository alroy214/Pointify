package com.alroy.pointify.designer

/** Local model text becomes only versioned bounded geometry; never interpreted as code. */
internal object LinkedPartRecipe {
    private const val MAX_TEXT = 512
    private const val VERSION_2 = 2
    private const val MAX_PHASE = 7
    private const val MIN_V2_LINES = 4
    private const val MAX_V2_LINES = 5
    private const val MIN_V2_PART_TOKENS = 8
    private const val V2_HINGE_INDEX = 3
    private const val V2_POLYGON_INDEX = 4
    private val phaseDigit = Regex("[0-7]")
    private const val MIN_VERTICES = 3
    private const val MAX_VERTICES = 10
    private const val RECIPE_LINES = 5
    private const val MAX_CHANNEL = 255
    private val coord = Regex("(?:[1-9]|1[0-6]),(?:[1-9]|1[0-6])")
    private val rgb = Regex("#[0-9a-fA-F]{6}")

    fun decode(reply: String): ByteArray {
        require(reply.length in 1..MAX_TEXT && reply.all { it == '\n' || it in ' '..'~' })
        val lines = reply.split('\n').map { it.split(' ') }
        if (lines[0] == listOf("linked-v2")) return decodeV2(lines)
        require(lines.size == RECIPE_LINES && lines[0] == listOf("linked-v1"))
        val hinge = attachment(lines[3], "hinge")
        val hotspot = attachment(lines[4], "hotspot")
        require(!hinge.contentEquals(hotspot))
        return byteArrayOf(1, 1, 1) + layer(lines[1], "base") + layer(lines[2], "part") +
            hinge + hotspot
    }

    private fun decodeV2(lines: List<List<String>>): ByteArray {
        require(lines.size in MIN_V2_LINES..MAX_V2_LINES)
        val parts = lines.subList(2, lines.lastIndex).map(::movingLayer)
        return byteArrayOf(VERSION_2.toByte(), parts.size.toByte()) +
            layer(lines[1], "base") + parts.fold(byteArrayOf(), ByteArray::plus) +
            attachment(lines.last(), "hotspot")
    }

    private fun movingLayer(line: List<String>): ByteArray {
        require(line.size >= MIN_V2_PART_TOKENS && line.first() == "part")
        require(phaseDigit.matches(line[2]))
        val kind = when (line[1]) {
            "swing" -> 0
            "flicker" -> 1
            else -> throw IllegalArgumentException("Unsupported motion mode")
        }
        val phase = line[2].toInt()
        require(phase in 0..MAX_PHASE)
        return byteArrayOf(kind.toByte(), phase.toByte()) + coordinate(line[V2_HINGE_INDEX]) +
            layer(listOf("part") + line.drop(V2_POLYGON_INDEX), "part")
    }

    private fun layer(line: List<String>, type: String): ByteArray {
        val count = line.size - 2
        require(count in MIN_VERTICES..MAX_VERTICES && line[0] == type && rgb.matches(line[1]))
        val points = line.drop(2)
        require(points.distinct().size == points.size)
        val color = line[1].drop(1).chunked(2).map { it.toInt(16) and MAX_CHANNEL }
        return (color + count).map(Int::toByte).toByteArray() +
            points.map(::coordinate).fold(byteArrayOf(), ByteArray::plus)
    }

    private fun attachment(line: List<String>, type: String): ByteArray {
        require(line.size == 2 && line[0] == type)
        return coordinate(line[1])
    }

    private fun coordinate(value: String): ByteArray {
        require(coord.matches(value))
        return value.split(',').map { it.toInt().toByte() }.toByteArray()
    }
}
