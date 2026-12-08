package com.alroy.pointify.nanosandbox

/** Bounded geometry, independent of ML Kit and Android. Coordinates are normalized to 0..96. */
internal data class VectorDesign(
    val sizeDp: Int,
    val hotspotX: Int,
    val hotspotY: Int,
    val layers: List<VectorLayer>,
)

internal data class VectorLayer(val rgb: Int, val commands: List<VectorCommand>)
internal sealed interface VectorCommand {
    data class Move(val x: Int, val y: Int) : VectorCommand
    data class Line(val x: Int, val y: Int) : VectorCommand
    data class Quad(val cx: Int, val cy: Int, val x: Int, val y: Int) : VectorCommand
    data class Cubic(val c1x: Int, val c1y: Int, val c2x: Int, val c2y: Int, val x: Int, val y: Int) : VectorCommand
    data object Close : VectorCommand
}

/** Strict V1 line format. No SVG, arbitrary code, transforms, external resources or unbounded paths. */
internal object VectorDesignParser {
    const val MAX_CHARS = 768
    const val MAX_LAYERS = 3
    const val MAX_COMMANDS = 24
    const val GRID = 96
    private val integer = Regex("[0-9]{1,2}")
    private val color = Regex("[0-9A-Fa-f]{6}")

    fun parse(raw: String): VectorDesign? {
        if (raw.length > MAX_CHARS) return null
        val lines = raw.trim(' ', '\n', '\r', '\t').lines()
        if (lines.size !in 2..MAX_LAYERS + 1) return null
        fun tokens(line: String) = line.trim(' ', '\t').split(Regex("[ \\t]+"))
        fun coord(s: String): Int? = s.takeIf(integer::matches)?.toInt()?.takeIf { it in 0..GRID }
        val header = tokens(lines.first())
        if (header.size != 4 || header[0] != "V1") return null
        val size = coord(header[1])?.takeIf { it in 16..64 } ?: return null
        val hx = coord(header[2]) ?: return null
        val hy = coord(header[3]) ?: return null
        val layers = mutableListOf<VectorLayer>()
        var total = 0
        for (line in lines.drop(1)) {
            val parts = tokens(line)
            if (parts.size < 3 || parts[0] != "F" || !color.matches(parts[1])) return null
            val commands = mutableListOf<VectorCommand>()
            var i = 2
            var open = false
            var segments = 0
            var start: Pair<Int, Int>? = null
            var end: Pair<Int, Int>? = null
            var nonCollinear = false
            var firstDirection: Pair<Int, Int>? = null
            while (i < parts.size) {
                val op = parts[i++]
                val count = when (op) { "M", "L" -> 2; "Q" -> 4; "C" -> 6; "Z" -> 0; else -> return null }
                if (++total > MAX_COMMANDS || i + count > parts.size) return null
                val v = parts.subList(i, i + count).map { coord(it) ?: return null }
                i += count
                fun observe(x: Int, y: Int) {
                    val origin = start ?: return
                    val dx = x - origin.first
                    val dy = y - origin.second
                    if (dx == 0 && dy == 0) return
                    val direction = firstDirection
                    if (direction == null) firstDirection = dx to dy
                    else if (direction.first * dy != direction.second * dx) nonCollinear = true
                }
                val cmd = when (op) {
                    "M" -> {
                        if (open) return null
                        open = true
                        segments = 0
                        start = v[0] to v[1]
                        end = start
                        firstDirection = null
                        nonCollinear = false
                        VectorCommand.Move(v[0], v[1])
                    }
                    "L", "Q", "C" -> {
                        if (!open) return null
                        for (j in v.indices step 2) observe(v[j], v[j + 1])
                        segments++
                        end = v[count - 2] to v[count - 1]
                        when (op) {
                            "L" -> VectorCommand.Line(v[0], v[1])
                            "Q" -> VectorCommand.Quad(v[0], v[1], v[2], v[3])
                            else -> VectorCommand.Cubic(v[0], v[1], v[2], v[3], v[4], v[5])
                        }
                    }
                    else -> {
                        if (!open || segments < 2 || !nonCollinear || end == null) return null
                        open = false
                        VectorCommand.Close
                    }
                }
                commands.add(cmd)
            }
            if (open || commands.isEmpty()) return null
            layers.add(VectorLayer(parts[1].toInt(16), commands.toList()))
        }
        return VectorDesign(size, hx, hy, layers.toList())
    }
}
