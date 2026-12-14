package com.alroy.pointify.designer

import kotlin.math.abs

internal object LinkedPartRenderer {
    private const val SIZE = 18
    private const val LAST_COORD = SIZE - 2
    private const val BORDER = SIZE - 1
    private const val FIXED_POINT_SCALE = 1_000_000
    private const val HALF_STEP = FIXED_POINT_SCALE / 2
    private const val UNSIGNED_BYTE = 255
    private const val MIN_VERTICES = 3
    private const val MAX_VERTICES = 10
    private const val MAX_RECIPE_BYTES = 55
    private const val MAX_V2_BYTES = 85
    private const val V2 = 2
    private const val MAX_PARTS = 2
    private const val FLICKER_SPAN = 4
    private const val MIN_PART_AREA = 5
    private const val MIN_DISTINCT_POSES = 3
    private const val MINIMUM_MOVED_NUMERATOR = 4
    private const val MINIMUM_MOVED_DENOMINATOR = 5
    private const val CHANNELS = 4
    private const val DELAY_CS = 13
    private val turn = listOf(
        1000000 to 0,
        978148 to -207912,
        927184 to -374607,
        978148 to -207912,
        1000000 to 0,
        978148 to 207912,
        927184 to 374607,
        978148 to 207912
    )
    private data class Point(val x: Int, val y: Int)
    private data class Layer(val rgba: List<Int>, val points: Set<Point>)
    private data class MotionLayer(val kind: Int, val phase: Int, val hinge: Point, val part: Layer)
    private val flicker = listOf(0, 1, 2, 1, 0, -1, -2, -1)
    private val pixels = (0 until SIZE).flatMap { y -> (0 until SIZE).map { x -> Point(x, y) } }

    private class Cursor(private val bytes: ByteArray) {
        private var i = 0
        fun number(): Int {
            require(i < bytes.size)
            return bytes[i++].toInt() and UNSIGNED_BYTE
        }
        fun done(): Boolean = i == bytes.size
        fun point(): Point = Point(number(), number()).also {
            require(it.x in 1..LAST_COORD && it.y in 1..LAST_COORD)
        }
        fun layer(): Layer {
            val rgba = listOf(number(), number(), number(), UNSIGNED_BYTE)
            val n = number()
            require(n in MIN_VERTICES..MAX_VERTICES)
            val verts = List(n) { point() }
            require(verts.toSet().size == n)
            val edges = verts.zip(verts.drop(1) + verts.first())
            require(edges.sumOf { (a, b) -> a.x * b.y - a.y * b.x } != 0)
            return Layer(rgba, pixels.filter { inside(it, edges) }.toSet())
        }
    }

    private fun inside(p: Point, edges: List<Pair<Point, Point>>): Boolean {
        var parity = false
        for ((a, b) in edges) {
            val turn = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
            if (turn == 0 && p.x in minOf(a.x, b.x)..maxOf(a.x, b.x) &&
                p.y in minOf(a.y, b.y)..maxOf(a.y, b.y)
            ) {
                return true
            }
            if ((a.y > p.y) != (b.y > p.y) && (turn > 0) == (b.y > a.y)) parity = !parity
        }
        return parity
    }

    private fun adjacent(p: Point): List<Point> =
        listOf(Point(p.x - 1, p.y), Point(p.x + 1, p.y), Point(p.x, p.y - 1), Point(p.x, p.y + 1))

    private fun connected(set: Set<Point>): Boolean {
        val first = set.firstOrNull() ?: return false
        val seen = mutableSetOf(first)
        val todo = ArrayDeque<Point>()
        todo.add(first)
        while (todo.isNotEmpty()) {
            adjacent(todo.removeLast()).filter {
                it in set && seen.add(it)
            }.forEach(todo::add)
        }
        return seen == set
    }

    private fun move(fixed: Layer, part: Layer, h: Point, c: Int, s: Int): ByteArray {
        val moved = pixels.filter { p ->
            val dx = p.x - h.x
            val dy = p.y - h.y
            p !in fixed.points && Point(
                h.x + Math.floorDiv(c * dx + s * dy + HALF_STEP, FIXED_POINT_SCALE),
                h.y + Math.floorDiv(-s * dx + c * dy + HALF_STEP, FIXED_POINT_SCALE)
            ) in part.points
        }.toSet()
        val supported = fixed.points + moved
        require(
            h in moved &&
                moved.size * MINIMUM_MOVED_DENOMINATOR >= part.points.size * MINIMUM_MOVED_NUMERATOR
        )
        require(connected(moved) && connected(supported))
        require(supported.none { it.x in listOf(0, BORDER) || it.y in listOf(0, BORDER) })
        val frame = ByteArray(SIZE * SIZE * CHANNELS)
        for ((i, p) in pixels.withIndex()) {
            val color = when (p) {
                in fixed.points -> fixed.rgba
                in moved -> part.rgba
                else -> continue
            }
            color.forEachIndexed { j, v -> frame[i * CHANNELS + j] = v.toByte() }
        }
        return frame
    }

    fun render(packet: ByteArray): ByteArray {
        require(packet.size <= MAX_V2_BYTES)
        val cursor = Cursor(packet)
        return when (cursor.number()) {
            1 -> renderV1(cursor, packet.size)
            V2 -> renderV2(cursor)
            else -> throw IllegalArgumentException("Unknown motion version")
        }
    }

    private fun renderV1(cursor: Cursor, bytes: Int): ByteArray {
        require(bytes <= MAX_RECIPE_BYTES && cursor.number() == 1 && cursor.number() == 1)
        val fixed = cursor.layer()
        val part = cursor.layer()
        val hinge = cursor.point()
        val hotspot = cursor.point()
        require(cursor.done() && fixed.points.none(part.points::contains))
        require(
            hotspot in fixed.points && hinge in part.points && part.points.size >= MIN_PART_AREA
        )
        require(connected(fixed.points) && adjacent(hinge).any(fixed.points::contains))
        val frames = turn.map { (c, s) -> move(fixed, part, hinge, c, s) }
        require(frames.map { it.toList() }.distinct().size >= MIN_DISTINCT_POSES)
        return envelope(hotspot, frames)
    }

    private fun envelope(hotspot: Point, frames: List<ByteArray>): ByteArray {
        val envelope = byteArrayOf(
            1,
            SIZE.toByte(),
            SIZE.toByte(),
            turn.size.toByte(),
            DELAY_CS.toByte(),
            hotspot.x.toByte(),
            hotspot.y.toByte()
        )
        return frames.fold(envelope, ByteArray::plus)
    }

    private fun renderV2(cursor: Cursor): ByteArray {
        val count = cursor.number()
        require(count in 1..MAX_PARTS)
        val base = cursor.layer()
        val parts = List(count) {
            val kind = cursor.number()
            val phase = cursor.number()
            val hinge = cursor.point()
            val part = cursor.layer()
            require(kind in 0..1 && phase in turn.indices)
            require(hinge in part.points && part.points.size >= MIN_PART_AREA)
            require(base.points.none(part.points::contains))
            require(adjacent(hinge).any(base.points::contains))
            MotionLayer(kind, phase, hinge, part)
        }
        val hotspot = cursor.point()
        require(cursor.done() && hotspot in base.points && connected(base.points))
        val restingPoints = parts.flatMap { it.part.points }
        require(restingPoints.distinct().size == restingPoints.size)
        val poses = parts.map { part -> turn.indices.map { movedPose(base, part, it) } }
        require(poses.all { it.distinct().size >= MIN_DISTINCT_POSES })
        val frames = turn.indices.map { index -> drawV2(base, parts, poses.map { it[index] }) }
        require(frames.map { it.toList() }.distinct().size >= MIN_DISTINCT_POSES)
        return envelope(hotspot, frames)
    }

    private fun movedPose(base: Layer, motion: MotionLayer, frame: Int): Set<Point> {
        val pose = (frame + motion.phase) % turn.size
        val hinge = motion.hinge
        val moved = pixels.filter { p ->
            p !in base.points && inversePose(p, motion, pose) in motion.part.points
        }.toSet()
        require(hinge in moved && connected(moved))
        require(adjacent(hinge).any(base.points::contains))
        require(
            moved.size * MINIMUM_MOVED_DENOMINATOR >=
                motion.part.points.size * MINIMUM_MOVED_NUMERATOR
        )
        require(moved.none { it.x in listOf(0, BORDER) || it.y in listOf(0, BORDER) })
        return moved
    }

    private fun inversePose(p: Point, motion: MotionLayer, pose: Int): Point {
        val hinge = motion.hinge
        val dx = p.x - hinge.x
        val dy = p.y - hinge.y
        if (motion.kind == 1) {
            val displacement = flicker[pose] * abs(dy).coerceAtMost(FLICKER_SPAN) / FLICKER_SPAN
            return Point(p.x - displacement, p.y)
        }
        val (c, s) = turn[pose]
        return Point(
            hinge.x + Math.floorDiv(c * dx + s * dy + HALF_STEP, FIXED_POINT_SCALE),
            hinge.y + Math.floorDiv(-s * dx + c * dy + HALF_STEP, FIXED_POINT_SCALE)
        )
    }

    private fun drawV2(base: Layer, parts: List<MotionLayer>, poses: List<Set<Point>>): ByteArray {
        require(poses.flatten().distinct().size == poses.sumOf { it.size })
        val frame = ByteArray(SIZE * SIZE * CHANNELS)
        for ((i, p) in pixels.withIndex()) {
            val layer = if (p in base.points) {
                base
            } else {
                parts.indices.firstOrNull { p in poses[it] }?.let { parts[it].part }
            }
            layer?.rgba?.forEachIndexed { j, value -> frame[i * CHANNELS + j] = value.toByte() }
        }
        return frame
    }
}
