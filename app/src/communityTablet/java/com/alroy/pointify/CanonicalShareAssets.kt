package com.alroy.pointify

import org.json.JSONObject

private const val PUBLIC_ASSETS =
    "https://github.com/" + "alroy214/Pointify/releases/download/community-cursor-library/"
private const val MAX_ASSET_BYTES = 2_000_000

internal fun positiveWhole(value: Any?): Boolean = when (value) {
    is Int -> value > 0
    is Long -> value > 0L
    else -> false
}

internal data class CanonicalShareAsset(
    val id: Long,
    val name: String,
    val digest: String,
    val size: Int
)

internal fun verifiedPublicShareAssets(
    index: JSONObject,
    proof: CanonicalExpertShareProof
): List<CanonicalShareAsset>? =
    verifiedCanonicalShareAssets(index, proof.stem, proof.creator.digest, proof.profileDigest)

internal fun verifiedCanonicalShareAssets(
    index: JSONObject,
    stem: String,
    imageDigest: String,
    profileDigest: String
): List<CanonicalShareAsset>? {
    if (!validShareIndex(index)) return null
    val assets = index.getJSONArray("assets")
    fun asset(suffix: String, digest: String): CanonicalShareAsset? {
        val named = (0 until assets.length()).map { assets.getJSONObject(it) }
            .filter { it.get("name") == stem + suffix }
        val row = named.singleOrNull() ?: return null
        val size = row.get("size")
        val id = row.get("id")
        val exact = row.keys().asSequence().toSet() == setOf("id", "name", "sha256", "size") &&
            positiveWhole(id) && size is Int && size in 1..MAX_ASSET_BYTES &&
            row.get("sha256") == digest
        return if (exact) {
            CanonicalShareAsset((id as Number).toLong(), stem + suffix, digest, size as Int)
        } else {
            null
        }
    }
    val png = asset(".png", imageDigest)
    val profile = asset(".pointify", profileDigest)
    return if (png != null && profile != null &&
        png.id != profile.id
    ) {
        listOf(png, profile)
    } else {
        null
    }
}

internal fun verifiedPublicSharePair(index: JSONObject, proof: CanonicalExpertShareProof): Boolean =
    verifiedPublicShareAssets(index, proof) != null

internal fun validReleaseAssetMetadata(metadata: JSONObject, asset: CanonicalShareAsset): Boolean =
    positiveWhole(metadata.opt("id")) && metadata.optLong("id") == asset.id &&
        metadata.opt("name") == asset.name && metadata.opt("size") == asset.size &&
        metadata.opt("state") == "uploaded" && metadata.opt("digest") == "sha256:" + asset.digest &&
        metadata.opt("browser_download_url") == PUBLIC_ASSETS + asset.name

internal fun verifiedPublicSharePage(markdown: String, proof: CanonicalExpertShareProof): Boolean =
    verifiedCanonicalSharePage(markdown, proof.stem, proof.creator.name, "Expert")

internal fun verifiedCanonicalSharePage(
    markdown: String,
    stem: String,
    creatorName: String,
    type: String
): Boolean {
    val handle = creatorName.removePrefix("@")
    val lines = markdown.lineSequence().map { it.trim() }.toList()
    val credit = "[`" + handle + "`](../creators/" + handle + "/)"
    val png = PUBLIC_ASSETS + stem + ".png"
    val profile = PUBLIC_ASSETS + stem + ".pointify"
    val downloads =
        "[**Download image**](" + png + ") · [**Download cursor profile**](" + profile + ")"
    val imageStart = "<a href=\"" + png + "\"><img src=\"" + png + "\" "
    return lines.filter { it.startsWith("Type:") } == listOf("Type: $type") &&
        lines.filter { "../creators/" in it } == listOf(credit) &&
        lines.count { it == downloads } == 1 &&
        lines.count { it.startsWith(imageStart) } == 1
}
