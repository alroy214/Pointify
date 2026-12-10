package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityExpertMedia
import com.google.firebase.firestore.DocumentSnapshot

private val expertKeys = setOf(
    "schema", "mime", "payload", "canvasWidth", "canvasHeight", "hotspotX", "hotspotY",
    "frameCount", "cycleMs", "sha256", "validatedAt"
)

/** Real PNG/GIF decoding and geometry checks still take place on the host before preview. */
internal fun DocumentSnapshot.safeExpertMedia(): CommunityExpertMedia {
    require(data?.keys == expertKeys && getLong("schema") == 1L && getTimestamp("validatedAt") != null)
    fun count(key: String, allowed: LongRange): Int =
        requireNotNull(getLong(key)).also { require(it in allowed) }.toInt()
    fun number(key: String): Double = requireNotNull(get(key) as? Number).toDouble()
    return CommunityExpertMedia(
        requireNotNull(getString("mime")),
        count("canvasWidth", 1L..128L), count("canvasHeight", 1L..128L),
        number("hotspotX"), number("hotspotY"), count("frameCount", 1L..24L),
        requireNotNull(getLong("cycleMs")), requireNotNull(getBlob("payload")).toBytes()
    ).also { require(it.sha256 == getString("sha256")) }
}
