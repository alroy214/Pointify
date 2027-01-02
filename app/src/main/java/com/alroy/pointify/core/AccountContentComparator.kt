package com.alroy.pointify.core

import java.security.MessageDigest

/** Content status is not provenance, and never grants permission to remove a device copy. */
internal enum class AccountContentPresence { Identical, Changed, Missing, Unknown }

/** Scoped to one immutable archive / one observed Studio snapshot. No network or writes.
 * Cache bounded normalized hashes, never image payloads. Null means a failed proof. */
internal class AccountContentComparator(
    private val archiveImages: Map<String, ByteArray>,
    private val localBytes: (String) -> ByteArray,
    private val normalize: (ByteArray) -> ByteArray
) {
    private data class ImageProof(val raw: String, val normalized: String)
    private val archiveProofs = mutableMapOf<String, ImageProof?>()
    private val localProofs = mutableMapOf<String, ImageProof?>()

    private fun digest(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun proof(id: String, archive: Boolean): ImageProof? {
        val cache = if (archive) archiveProofs else localProofs
        if (cache.containsKey(id)) return cache[id]
        val checked: ImageProof? = recoverOperation(onFailure = { null }) {
            val bytes = if (archive) archiveImages.getValue(id) else localBytes(id)
            require(bytes.size in 1..MAX_POINTER_IMAGE_BYTES)
            val normalized = normalize(bytes)
            require(normalized.size in 1..MAX_POINTER_IMAGE_BYTES)
            ImageProof(digest(bytes), digest(normalized))
        }
        cache[id] = checked
        return checked
    }

    private fun imageMatchesRecipe(design: PointerDesign, proof: ImageProof?): Boolean =
        design.imageId == null && design.expertRecipe == null ||
            proof != null && (
                design.expertRecipe == null ||
                    design.expertRecipe.rasterSha256 == proof.raw
                )

    private fun compare(
        source: SavedPointer,
        local: SavedPointer,
        sourceProof: ImageProof?
    ): AccountContentPresence {
        val a = source.design
        val b = local.design
        return when {
            a.localMicroPointerImage != null || b.localMicroPointerImage != null ->
                AccountContentPresence.Unknown
            (a.imageId == null) != (b.imageId == null) ||
                !b.sameRestoredRecipeDesign(a, b.imageId) -> AccountContentPresence.Changed
            else -> compareImage(b, sourceProof)
        }
    }

    private fun compareImage(
        design: PointerDesign,
        sourceProof: ImageProof?
    ): AccountContentPresence {
        val deviceProof = design.imageId?.let { proof(it, false) }
        return when {
            !imageMatchesRecipe(design, deviceProof) -> AccountContentPresence.Unknown
            sourceProof?.normalized == deviceProof?.normalized -> AccountContentPresence.Identical
            else -> AccountContentPresence.Changed
        }
    }

    /** Only exact content on an existing linked local copy is idempotent download success. */
    fun linkedCopyAlreadyPresent(state: StudioState, key: String, source: SavedPointer): Boolean =
        state.linkedAccountCopy(key) != null &&
            presence(state, key, source) == AccountContentPresence.Identical

    fun presence(state: StudioState, key: String, source: SavedPointer): AccountContentPresence {
        val sourceProof = source.design.imageId?.let { proof(it, true) }
        val linked = state.linkedAccountCopy(key)
        return when {
            source.design.localMicroPointerImage != null ||
                !imageMatchesRecipe(source.design, sourceProof) -> AccountContentPresence.Unknown
            linked != null -> linkedPresence(source, linked, sourceProof)
            // A dangling provenance record is not proof of absence.
            key in state.accountDesignCopies -> AccountContentPresence.Unknown
            else -> unlinkedPresence(state, source, sourceProof)
        }
    }

    private fun linkedPresence(
        source: SavedPointer,
        linked: SavedPointer,
        sourceProof: ImageProof?
    ): AccountContentPresence {
        val status = compare(source, linked, sourceProof)
        return if (status == AccountContentPresence.Identical && linked.name != source.name) {
            AccountContentPresence.Changed
        } else {
            status
        }
    }

    private fun unlinkedPresence(
        state: StudioState,
        source: SavedPointer,
        sourceProof: ImageProof?
    ): AccountContentPresence {
        val plausible = state.saved.filter { candidate ->
            candidate.id == source.id || candidate.name == source.name ||
                (
                    (candidate.design.imageId == null) == (source.design.imageId == null) &&
                        candidate.design.sameRestoredRecipeDesign(
                            source.design,
                            candidate.design.imageId
                        )
                    )
        }
        val results = plausible.map { compare(source, it, sourceProof) }
        return when {
            // Exact content existence does not require a unique provenance link.
            // Even multiple matches prove there is a matching design; none grants removal.
            AccountContentPresence.Identical in results -> AccountContentPresence.Identical
            AccountContentPresence.Unknown in results -> AccountContentPresence.Unknown
            plausible.isNotEmpty() -> AccountContentPresence.Changed
            else -> AccountContentPresence.Missing
        }
    }
}
