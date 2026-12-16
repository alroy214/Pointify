package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityExpertMedia
import com.google.firebase.firestore.DocumentSnapshot
import java.util.Base64

private val expertKeys = setOf(
    "schema", "mime", "payload", "canvasWidth", "canvasHeight", "hotspotX", "hotspotY",
    "frameCount", "cycleMs", "sha256", "validatedAt"
)

/** Real PNG/GIF decoding and geometry checks still take place on the host before preview. */
internal fun DocumentSnapshot.safeExpertMedia(): CommunityExpertMedia {
    require(data?.keys == expertKeys)
    return decodeExpertMedia(requireNotNull(getBlob("payload")).toBytes())
}

/** The Spark operator can enter canonical small assets in the existing Firebase console. */
internal fun DocumentSnapshot.safeSparkPresetMedia(): CommunityExpertMedia {
    if (data?.keys == expertKeys) return safeExpertMedia()
    require(data?.keys == expertKeys - "payload" + "payloadBase64")
    return decodeExpertMedia(safeSparkPresetBase64(requireNotNull(getString("payloadBase64"))))
}

private val sparkBase64Syntax = Regex("[A-Za-z0-9+/]+={0,2}")

internal fun safeSparkPresetBase64(value: String): ByteArray {
    require(value.length in 4..16_384 && value.length % 4 == 0 && sparkBase64Syntax.matches(value))
    val decoded = Base64.getDecoder().decode(value)
    require(decoded.isNotEmpty() && decoded.size <= 12_288)
    require(Base64.getEncoder().encodeToString(decoded) == value)
    return decoded
}

private fun DocumentSnapshot.decodeExpertMedia(bytes: ByteArray): CommunityExpertMedia {
    require(getLong("schema") == 1L && getTimestamp("validatedAt") != null)
    fun count(key: String, allowed: LongRange): Int =
        requireNotNull(getLong(key)).also { require(it in allowed) }.toInt()
    fun number(key: String): Double = requireNotNull(get(key) as? Number).toDouble()
    return CommunityExpertMedia(
        requireNotNull(getString("mime")),
        count("canvasWidth", 1L..128L), count("canvasHeight", 1L..128L),
        number("hotspotX"), number("hotspotY"), count("frameCount", 1L..24L),
        requireNotNull(getLong("cycleMs")), bytes
    ).also { require(it.sha256 == getString("sha256")) }
}
