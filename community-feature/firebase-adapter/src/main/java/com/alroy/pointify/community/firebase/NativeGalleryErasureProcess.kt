package com.alroy.pointify.community.firebase

/** Production delegates exact SDK/REST operations; the state machine owns their order. */
internal interface NativeGalleryErasureSteps<B> {
    suspend fun snapshot(receipt: String): B?
    fun sameOwner(first: B, current: B): Boolean
    suspend fun contract(binding: B): NativeGalleryDeletionContract?
    suspend fun markers(binding: B): Boolean
    suspend fun retired(binding: B, contract: NativeGalleryDeletionContract): Boolean
    suspend fun clearSlots(binding: B): Boolean
    suspend fun slotsAbsent(binding: B): Boolean
    suspend fun cleanInventory(binding: B, contract: NativeGalleryDeletionContract): Boolean
    suspend fun inventoryAbsent(binding: B, contract: NativeGalleryDeletionContract): Boolean
    suspend fun deleteAuthLast(binding: B): NativeSparkWorkOutcome
}

internal suspend fun <B : Any> runNativeGalleryErasureProcess(
    receipt: String,
    steps: NativeGalleryErasureSteps<B>,
): NativeSparkWorkOutcome? {
    val binding = steps.snapshot(receipt) ?: return null
    val contract = steps.contract(binding)
    val verified = contract?.let { verifiedRetirement(receipt, binding, it, steps) }
    return if (verified == null) NativeSparkWorkOutcome.MoreWorkOrUnresolved else steps.deleteAuthLast(verified)
}

private suspend fun <B : Any> verifiedRetirement(
    receipt: String,
    binding: B,
    contract: NativeGalleryDeletionContract,
    steps: NativeGalleryErasureSteps<B>,
): B? {
    // The admission fence and exact retirement proof precede all cleanup.
    val ready = steps.markers(binding) && steps.retired(binding, contract) && steps.clearSlots(binding)
    val sweep = if (ready) steps.snapshot(receipt) else null
    if (sweep == null || !steps.sameOwner(binding, sweep) || steps.contract(sweep) != contract ||
        !steps.slotsAbsent(sweep) || !steps.cleanInventory(sweep, contract)
    ) return null

    // A fresh server snapshot, not an ACK or cached cleanup plan, is the final authority.
    val verified = steps.snapshot(receipt)
    return verified?.takeIf {
        steps.sameOwner(binding, it) && steps.inventoryAbsent(it, contract) && steps.slotsAbsent(it) &&
            steps.markers(it) && steps.contract(it) == contract && steps.retired(it, contract)
    }
}
