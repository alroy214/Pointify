package com.alroy.pointify.community.firebase

internal data class CommittedRegularVisibility(val slot: Int, val incarnation: String) {
    val path: String get() = "regular/slots/$slot/reconcile"
}

private val regularIncarnationHint = Regex("[1-9][0-9]{0,10}:(0|[1-9][0-9]{0,8})")

/** Return an owner wake only after a vector publication crossed the public boundary. */
internal fun regularVisibilityReconcileHint(
    slot: String?,
    before: String?,
    after: Any?,
    incarnation: String?,
): CommittedRegularVisibility? {
    val affectsPublic = (before == "published" && after == "hidden") ||
        (before == "hidden" && after == "published")
    if (!affectsPublic || incarnation == null || !regularIncarnationHint.matches(incarnation)) {
        return null
    }
    val number = slot?.toIntOrNull()?.takeIf { it in 1..10 && it.toString() == slot }
        ?: return null
    return CommittedRegularVisibility(number, incarnation)
}
