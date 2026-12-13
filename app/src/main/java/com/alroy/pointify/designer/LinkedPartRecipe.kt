package com.alroy.pointify.designer

/** Local model text becomes only versioned bounded geometry; never interpreted as code. */
internal object LinkedPartRecipe {
    private const val MAX_TEXT = 384
    private const val MIN_VERTICES = 3
    private const val MAX_VERTICES = 10
    private const val RECIPE_LINES = 5
    private const val MAX_CHANNEL = 255
    private val coord = Regex("(?:[1-9]|1[0-6]),(?:[1-9]|1[0-6])")
    private val rgb = Regex("#[0-9a-fA-F]{6}")

    fun decode(reply: String): ByteArray {
        require(reply.length in 1..MAX_TEXT && reply.all { it == '\n' || it in ' '..'~' })
        val lines = reply.split('\n').map { it.split(' ') }
        require(lines.size == RECIPE_LINES && lines[0] == listOf("linked-v1"))
        val hinge = attachment(lines[3], "hinge")
        val hotspot = attachment(lines[4], "hotspot")
        require(!hinge.contentEquals(hotspot))
        return byteArrayOf(1, 1, 1) + layer(lines[1], "base") + layer(lines[2], "part") +
            hinge + hotspot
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
