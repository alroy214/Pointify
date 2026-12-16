package com.alroy.pointify.community

import java.security.MessageDigest

/** Bounded transport, not proof of which app or model generated the bytes. */
class CommunityExpertMedia(
    val mime: String,
    val canvasWidth: Int,
    val canvasHeight: Int,
    val hotspotX: Double,
    val hotspotY: Double,
    val frameCount: Int,
    val cycleMs: Long,
    encoded: ByteArray
) {
    private val bytes: ByteArray
    val sha256: String

    init {
        require(canvasWidth in 1..128 && canvasHeight in 1..128)
        require(hotspotX.isFinite() && hotspotX >= 0 && hotspotX < 1)
        require(hotspotY.isFinite() && hotspotY >= 0 && hotspotY < 1)
        require(encoded.size in 1..262_144)
        require(
            (mime == "image/png" && frameCount == 1 && cycleMs == 0L) ||
                (mime == "image/gif" && frameCount in 2..24 &&
                    cycleMs in frameCount * 125L..minOf(12_000L, frameCount * 2_000L))
        )
        bytes = encoded.copyOf()
        sha256 = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }

    fun bytesCopy(): ByteArray = bytes.copyOf()

    fun matches(other: CommunityExpertMedia): Boolean =
        sha256 == other.sha256 && mime == other.mime && canvasWidth == other.canvasWidth &&
            canvasHeight == other.canvasHeight && hotspotX == other.hotspotX &&
            hotspotY == other.hotspotY && frameCount == other.frameCount && cycleMs == other.cycleMs
}

/** The ordinary Firebase client never implements this via direct Firestore writes. */
fun interface TrustedExpertMediaPublication {
    suspend fun publish(
        slot: Int,
        category: CommunityCategory,
        pointer: CommunityPointer,
        media: CommunityExpertMedia
    ): String

    /** Null uses the existing vector slot selection unless a route explicitly fixes its own board slot. */
    suspend fun fixedSlot(): Int? = null

    val requiresFixedSlot: Boolean get() = false
}
