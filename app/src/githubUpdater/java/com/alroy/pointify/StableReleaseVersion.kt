package com.alroy.pointify

internal data class StableReleaseVersion(val major: Int, val minor: Int, val patch: Int) :
    Comparable<StableReleaseVersion> {
    override fun compareTo(other: StableReleaseVersion): Int =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })

    override fun toString() = "$major.$minor.$patch"

    companion object {
        private val pattern =
            Regex("(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})")

        fun parse(value: String): StableReleaseVersion? {
            val match = pattern.matchEntire(value) ?: return null
            val (major, minor, patch) = match.destructured
            return StableReleaseVersion(major.toInt(), minor.toInt(), patch.toInt())
        }

        fun parseTag(tag: String): StableReleaseVersion? =
            if (tag.startsWith("v")) parse(tag.drop(1)) else null
    }
}
