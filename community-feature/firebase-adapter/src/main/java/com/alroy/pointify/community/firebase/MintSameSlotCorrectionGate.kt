package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityPointer

/** Read-only decision for the protected native sequence. Does not issue or authorize a mutation. */
internal object MintSameSlotCorrectionGate {
    data class PublicTitle(
        val title: String,
        val stableId: String,
        val pointer: CommunityPointer,
    )

    // These values must be obtained from the ordinary authenticated app status lookup.
    data class CurrentOwnerBinding(
        val stableId: String,
        val slot: Int,
        val incarnation: String,
        val revision: String,
        val updatable: Boolean,
    )

    data class UpdateFence(val slot: Int, val incarnation: String, val revision: String, val stableId: String)

    fun approve(
        inventory: List<MintFrameSlot>,
        observedTitle: PublicTitle?,
        ownerBinding: CurrentOwnerBinding?,
    ): UpdateFence? {
        val recipe = ApprovedOwnerRecipe.MINT
        if (inventory.size !in 1..10 || inventory.any { it.slot !in 1..10 } ||
            inventory.map { it.slot }.toSet().size != inventory.size ||
            inventory.any { recipe.matches(it.pointer) }
        ) return null
        val row = inventory.filter { recipe.suspicious(it.pointer) }.singleOrNull() ?: return null
        val p = row.pointer
        if (row.status != "published" || p.shape != recipe.shape || p.fill != recipe.fill ||
            p.outline != recipe.outline || p.opacity.toFloat() != 1f || p.x.toFloat() != recipe.x ||
            p.y.toFloat() != recipe.y ||
            (p.size.toFloat() == recipe.size && p.stroke.toFloat() == recipe.stroke)
        ) return null // Only a size/outline correction, never reinterpret another design.
        if (observedTitle == null || observedTitle.title != "Mint Frame" || observedTitle.pointer != p ||
            ownerBinding == null || !ownerBinding.updatable || ownerBinding.slot != row.slot ||
            ownerBinding.stableId != observedTitle.stableId ||
            !ownerBinding.stableId.matches(Regex("^[a-f0-9]{64}$")) ||
            row.createdSeconds <= 0 || row.createdNanos !in 0..999999999 ||
            ownerBinding.incarnation != "${row.createdSeconds}:${row.createdNanos}" ||
            !ownerBinding.revision.matches(Regex("^20[0-9]{2}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:[.][0-9]{1,9})?Z$"))
        ) return null
        return UpdateFence(row.slot, ownerBinding.incarnation, ownerBinding.revision, ownerBinding.stableId)
    }
}
