package com.alroy.pointify

import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private val websiteOpaqueId = Regex("[a-f0-9]{64}")
private val websitePngHeader = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
private const val WEBSITE_MAX_PNG_BYTES = 262_144
private const val WEBSITE_MIN_PNG_BYTES = 33
private const val WEBSITE_UNSIGNED_MASK = 0xff

/** A lease of one already visible Firestore projection, never a user-supplied URL. */
internal data class WebsiteExpertShareWitness(
    val opaqueId: String,
    val revision: Long,
    val publicationId: String,
    val mime: String,
    val digest: String,
    val hotspotX: Double,
    val hotspotY: Double,
    val publicTitle: String?
) {
    fun valid(): Boolean =
        revision >= 0 && mime == "image/png" &&
            websiteOpaqueId.matches(opaqueId) && websiteOpaqueId.matches(publicationId) &&
            websiteOpaqueId.matches(digest) && hotspotX in 0.0..0.99 && hotspotY in 0.0..0.99
}

internal fun websiteExpertShareUrl(witness: WebsiteExpertShareWitness): String? =
    witness.takeIf { it.valid() }?.let { "https://pointify.web.app/cursor/${it.opaqueId}" }

/**
 * Explicit tap only; the exact native reader verifies the document and whole recipe.
 * Check the same visible witness both before and after suspended work.
 */
internal suspend fun exactWebsiteExpertShare(
    tapped: WebsiteExpertShareWitness,
    current: () -> WebsiteExpertShareWitness?,
    read: suspend () -> ByteArray,
    decode: suspend (ByteArray) -> Boolean
): String? {
    val url = websiteExpertShareUrl(tapped) ?: return null
    currentCoroutineContext().ensureActive()
    if (current() != tapped) return null
    val bytes = read()
    currentCoroutineContext().ensureActive()
    if (current() != tapped || bytes.size !in WEBSITE_MIN_PNG_BYTES..WEBSITE_MAX_PNG_BYTES ||
        !bytes.copyOfRange(0, websitePngHeader.size).contentEquals(websitePngHeader)
    ) {
        return null
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and WEBSITE_UNSIGNED_MASK) }
    if (digest != tapped.digest || !decode(bytes)) return null
    currentCoroutineContext().ensureActive()
    return url.takeIf { current() == tapped }
}
