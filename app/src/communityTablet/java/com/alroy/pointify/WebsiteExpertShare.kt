package com.alroy.pointify

import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private val websiteOpaqueId = Regex("[a-f0-9]{64}")
private val websitePngHeader = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
private const val WEBSITE_MAX_PNG_BYTES = 262_144
private const val WEBSITE_MIN_PNG_BYTES = 33
private const val WEBSITE_UNSIGNED_MASK = 0xff
private const val WEBSITE_MAX_HOTSPOT = 0.99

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
    fun valid(): Boolean {
        val identitiesValid = websiteOpaqueId.matches(opaqueId) &&
            websiteOpaqueId.matches(publicationId) &&
            websiteOpaqueId.matches(digest)
        val mediaValid = mime == "image/png" &&
            hotspotX in 0.0..WEBSITE_MAX_HOTSPOT &&
            hotspotY in 0.0..WEBSITE_MAX_HOTSPOT
        return revision >= 0 && identitiesValid && mediaValid
    }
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
    return if (current() == tapped) {
        val bytes = read()
        currentCoroutineContext().ensureActive()
        if (current() == tapped && exactWebsitePng(bytes, tapped.digest) && decode(bytes)) {
            currentCoroutineContext().ensureActive()
            url.takeIf { current() == tapped }
        } else {
            null
        }
    } else {
        null
    }
}

private fun exactWebsitePng(bytes: ByteArray, expectedDigest: String): Boolean {
    val valid = bytes.size in WEBSITE_MIN_PNG_BYTES..WEBSITE_MAX_PNG_BYTES &&
        bytes.copyOfRange(0, websitePngHeader.size).contentEquals(websitePngHeader)
    return valid && MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and WEBSITE_UNSIGNED_MASK) } == expectedDigest
}

/** Shares the existing bounded share permit; no independent catalog or remote client. */
internal class WebsiteExpertShareAccess(
    private val source: ExpertGuestSource,
    private val checks: Semaphore
) {
    fun witness(record: ExpertGuestRecipe): WebsiteExpertShareWitness? =
        source.websiteShareWitness(record)

    suspend fun link(
        record: ExpertGuestRecipe,
        witness: WebsiteExpertShareWitness
    ): String? = checks.withPermit { source.websiteShareLink(record, witness) }
}

internal fun ExpertGuestThumbnails.websiteShareWitness(
    record: ExpertGuestRecipe
): WebsiteExpertShareWitness? = websiteShare.witness(record)

internal suspend fun ExpertGuestThumbnails.websiteShareLink(
    record: ExpertGuestRecipe,
    witness: WebsiteExpertShareWitness
): String? = websiteShare.link(record, witness)
