package com.alroy.pointify.designer

import com.alroy.pointify.engine.CursorGif
import kotlin.math.abs
import kotlin.math.roundToInt

/** Animate exact pixels from the local sprite model without inventing geometry. */
internal class ExpertSpriteMotion private constructor(
    private val raster: IntArray,
    private val regions: List<Region>
) {
    private data class Point(val x: Int, val y: Int) {
        val index: Int get() = y * SIDE + x
        val neighbors: List<Point> get() =
            listOf(Point(x - 1, y), Point(x + 1, y), Point(x, y - 1), Point(x, y + 1))
        val inside: Boolean get() = x in 1 until SIDE - 1 && y in 1 until SIDE - 1
    }

    private data class Region(val label: Char, val color: Int, val points: Set<Point>)
    private data class Choice(val region: Region, val swing: Boolean)

    fun plannerInput(): String = buildString {
        append("The map uses . for empty and # for unlisted stationary paint.\n")
        for (region in regions) {
            val color = (region.color and RGB).toString(HEX_RADIX).uppercase()
            append(region.label).append(" #").append(color.padStart(RGB_DIGITS, '0'))
                .append(" area ").append(region.points.size).append('\n')
        }
        val byPoint = regions.flatMap { region -> region.points.map { it to region.label } }.toMap()
        for (y in 0 until SIDE) {
            for (x in 0 until SIDE) {
                val p = Point(x, y)
                append(byPoint[p] ?: if (raster[p.index] != 0) '#' else '.')
            }
            append('\n')
        }
    }

    fun animate(reply: String): ExpertAnimatedCursor {
        val parts = choices(reply)
        val moving = parts.flatMap { it.region.points }.toSet()
        val fixed = raster.indices.filter { raster[it] != 0 }
            .map { Point(it % SIDE, it / SIDE) }.filterNot(moving::contains).toSet()
        require(fixed.size >= moving.size && fixed.isNotEmpty())
        val anchor = Point(SIDE / 2, SIDE / 2)
        require(anchor in fixed)
        val tracks = parts.mapIndexed { i, part -> poses(part, fixed, i * HALF_CYCLE) }
        val frames = buildFrames(parts, fixed, tracks)
        return encode(frames, anchor)
    }

    private fun choices(reply: String): List<Choice> {
        require(reply.length <= MAX_REPLY && reply.all { it == '\n' || it in ' '..'~' })
        val rows = reply.trimEnd('\n').split('\n')
        require(rows.size in MIN_PLAN_LINES..MAX_PLAN_LINES && rows[0] == "regions-v1")
        val choices = rows.drop(1).map { line ->
            val match = requireNotNull(PLAN_LINE.matchEntire(line))
            val region = regions.single { it.label.toString() == match.groupValues[1] }
            Choice(region, match.groupValues[2] == "swing")
        }
        require(choices.map { it.region.label }.distinct().size == choices.size)
        return choices
    }

    private fun poses(part: Choice, fixed: Set<Point>, phase: Int): List<Set<Point>> {
        val source = part.region.points
        val contacts = source.filter { p -> p.neighbors.any(fixed::contains) }.toSet()
        require(contacts.isNotEmpty())
        val center = Point(
            source.map(Point::x).average().roundToInt(),
            source.map(Point::y).average().roundToInt()
        )
        val joint = nearest(contacts, center)
        val axisX = center.x - joint.x
        val axisY = center.y - joint.y
        val poses = List(SWING.size) { step ->
            val pose = (step + phase) % SWING.size
            if (pose == 0 || pose == HALF_CYCLE) {
                source
            } else {
                val moved = renderPose(part, joint, axisX to axisY, pose) - fixed
                require(joint in moved && moved.size * AREA_MULTIPLIER >= source.size * AREA_KEEP)
                require(moved.all(Point::inside) && isConnected(moved))
                moved
            }
        }
        require(poses.distinct().size >= MIN_POSES)
        return poses
    }

    private fun renderPose(
        part: Choice,
        joint: Point,
        axis: Pair<Int, Int>,
        pose: Int
    ): Set<Point> = buildSet {
        for (y in -OVERSCAN until SIDE + OVERSCAN) {
            for (x in -OVERSCAN until SIDE + OVERSCAN) {
                val covered = OFFSETS.sumOf { oy ->
                    OFFSETS.count { ox ->
                        val pixel = inverse(part.swing, joint, axis, pose, x + ox, y + oy)
                        pixel in part.region.points
                    }
                }
                if (covered >= MIN_COVERAGE) add(Point(x, y))
            }
        }
    }

    private fun inverse(
        swing: Boolean,
        joint: Point,
        axis: Pair<Int, Int>,
        pose: Int,
        x: Double,
        y: Double
    ): Point {
        val dx = x - joint.x
        val dy = y - joint.y
        if (!swing) {
            val vertical = abs(axis.second) >= abs(axis.first)
            val reach = if (vertical) abs(dy) else abs(dx)
            val bend = BEND[pose] * reach.coerceAtMost(BEND_SPAN) / BEND_SPAN
            return Point(
                (x - if (vertical) bend else 0.0).roundToInt(),
                (y - if (vertical) 0.0 else bend).roundToInt()
            )
        }
        val (c, s) = SWING[pose]
        return Point(
            joint.x + (c * dx + s * dy).roundToInt(),
            joint.y + (-s * dx + c * dy).roundToInt()
        )
    }

    private fun buildFrames(
        parts: List<Choice>,
        fixed: Set<Point>,
        tracks: List<List<Set<Point>>>
    ): List<IntArray> = List(SWING.size) { f ->
        val frame = IntArray(raster.size)
        for (p in fixed) frame[p.index] = raster[p.index]
        tracks.forEachIndexed { i, poses ->
            for (p in poses[f]) {
                require(frame[p.index] == 0)
                frame[p.index] = parts[i].region.color
            }
        }
        if (f == 0) require(frame.contentEquals(raster))
        frame
    }

    private fun encode(frames: List<IntArray>, anchor: Point): ExpertAnimatedCursor {
        val colors = raster.asSequence().filter { it != 0 }
            .map { it and RGB }.distinct().sorted().toList()
        require(colors.size in 1..MAX_COLORS)
        val palette = colors.withIndex().associate { (i, color) -> color to i + 1 }
        val indexed = frames.map { frame ->
            ByteArray(frame.size) { p ->
                if (frame[p] == 0) 0 else palette.getValue(frame[p] and RGB).toByte()
            }
        }
        val gif = GifPulseEncoder.encode(
            SIDE,
            SIDE,
            indexed,
            colors.toIntArray(),
            IntArray(frames.size) { DELAY_CS }
        )
        val decoded = CursorGif.decode(gif.inputStream())
        require(decoded.width == SIDE && decoded.height == SIDE && decoded.exactTiming)
        require(decoded.frames.size == frames.size)
        require(
            decoded.frames.indices.all { i ->
                val frame = decoded.frames[i]
                frame.delayMs == DELAY_MS && frame.pixels.contentEquals(frames[i])
            }
        )
        return ExpertAnimatedCursor(gif, anchor.x, anchor.y)
    }

    companion object {
        private const val SIDE = 32
        private const val MAX_SOURCE = 24
        private const val OVERSCAN = 8
        private const val MIN_AREA = 3
        private const val MIN_POSES = 3
        private const val HALF_CYCLE = 4
        private const val MAX_REGIONS = 22
        private const val MAX_REPLY = 100
        private const val MIN_PLAN_LINES = 2
        private const val MAX_PLAN_LINES = 3
        private const val HEX_RADIX = 16
        private const val RGB_DIGITS = 6
        private const val RGB = 0xffffff
        private const val OPAQUE = 0xff
        private const val ALPHA = 24
        private const val MAX_COLORS = 255
        private const val AREA_MULTIPLIER = 4
        private const val AREA_KEEP = 3
        private const val MIN_COVERAGE = 2
        private const val DELAY_CS = 13
        private const val DELAY_MS = 130L
        private const val BEND_SPAN = 6.0
        private val OFFSETS = doubleArrayOf(-.34, 0.0, .34)
        private val BEND = doubleArrayOf(0.0, 1.0, 2.0, 1.0, 0.0, -1.0, -2.0, -1.0)
        private val SWING = listOf(
            1.0 to 0.0,
            .978148 to -.207912,
            .927184 to -.374607,
            .978148 to -.207912,
            1.0 to 0.0,
            .978148 to .207912,
            .927184 to .374607,
            .978148 to .207912
        )
        private val PLAN_LINE = Regex("part ([A-V]) (swing|flicker)")

        fun from(width: Int, height: Int, pixels: IntArray): ExpertSpriteMotion {
            require(width in 1..MAX_SOURCE && height in 1..MAX_SOURCE)
            require(pixels.size == width * height)
            val raster = IntArray(SIDE * SIDE)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val value = pixels[y * width + x]
                    val alpha = value ushr ALPHA
                    require(alpha == 0 || alpha == OPAQUE)
                    if (alpha == OPAQUE) {
                        raster[(y + (SIDE - height) / 2) * SIDE + x + (SIDE - width) / 2] = value
                    }
                }
            }
            val regions = selectable(raster)
            require(regions.isNotEmpty())
            return ExpertSpriteMotion(raster, regions)
        }

        private fun selectable(raster: IntArray): List<Region> {
            val all = raster.indices.filter { raster[it] != 0 }.map { Point(it % SIDE, it / SIDE) }
            val unassigned = all.toMutableSet()
            val components = all.mapNotNull { p ->
                if (p !in unassigned) {
                    null
                } else {
                    val color = raster[p.index]
                    val own = component(p) { q ->
                        q.inside && q in unassigned && raster[q.index] == color
                    }
                    unassigned.removeAll(own)
                    val attached = own.any { q ->
                        q.neighbors.any { a -> a.inside && raster[a.index] != 0 && a !in own }
                    }
                    own.takeIf { attached && it.size in MIN_AREA..all.size / 2 }
                }
            }
            return components.sortedByDescending(Set<Point>::size).take(MAX_REGIONS)
                .mapIndexed { i, points -> Region('A' + i, raster[points.first().index], points) }
        }

        private fun component(start: Point, accept: (Point) -> Boolean): Set<Point> = buildSet {
            val remaining = ArrayDeque<Point>()
            remaining.add(start)
            while (remaining.isNotEmpty()) {
                val p = remaining.removeFirst()
                if (accept(p) && add(p)) remaining.addAll(p.neighbors)
            }
        }

        private fun isConnected(points: Set<Point>): Boolean =
            component(points.first(), points::contains).size == points.size

        private fun nearest(points: Set<Point>, target: Point): Point =
            points.minWith(compareBy({ abs(it.x - target.x) + abs(it.y - target.y) }, { it.index }))
    }
}
