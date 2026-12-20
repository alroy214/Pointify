package com.alroy.pointify.community.firebase

import org.json.JSONObject

internal data class RegularDeliveryIdentity(val uid: String, val generationMs: Long) {
    init {
        require(uid.isNotBlank() && generationMs > 0)
    }
}

internal enum class RegularDeliveryReceipt {
    ACCEPTED, PENDING, LEGACY_NO_RECEIPT, UNAVAILABLE, STOP,
}

private val legacyReceipt = Regex("""\s*\{\s*"status"\s*:\s*"reconciled"\s*}\s*""")
private val unavailableReceipt = Regex("""\s*\{\s*"status"\s*:\s*"unavailable"\s*}\s*""")
private val statusFirst = Regex(
    """\s*\{\s*"status"\s*:\s*"reconciled"\s*,\s*"delivery"\s*:\s*"(accepted|pending)"\s*}\s*""",
)
private val deliveryFirst = Regex(
    """\s*\{\s*"delivery"\s*:\s*"(accepted|pending)"\s*,\s*"status"\s*:\s*"reconciled"\s*}\s*""",
)

/** Exact literals and keys: reject duplicate keys, extra diagnostics, and coerced JSON values. */
internal fun decodeRegularDeliveryReceipt(code: Int, json: String): RegularDeliveryReceipt {
    if (json.length > 256) return RegularDeliveryReceipt.STOP
    if (code == 503 && unavailableReceipt.matches(json)) return RegularDeliveryReceipt.UNAVAILABLE
    if (code != 200) return RegularDeliveryReceipt.STOP
    if (legacyReceipt.matches(json)) return RegularDeliveryReceipt.LEGACY_NO_RECEIPT
    return when ((statusFirst.matchEntire(json) ?: deliveryFirst.matchEntire(json))?.groupValues?.get(1)) {
        "accepted" -> RegularDeliveryReceipt.ACCEPTED
        "pending" -> RegularDeliveryReceipt.PENDING
        else -> RegularDeliveryReceipt.STOP
    }
}

/** Sends a wake for an already-committed visibility change; it never repeats a mutation. */
internal suspend fun requestRegularDeliveryReceipt(
    visibility: CommittedRegularVisibility,
    expected: RegularDeliveryIdentity,
    current: () -> RegularDeliveryIdentity?,
    session: suspend () -> Pair<String, String>,
    exchange: suspend (path: String, token: String, body: JSONObject) -> Pair<Int, String>,
): RegularDeliveryReceipt {
    if (current() != expected || visibility.slot !in 1..10 ||
        !visibility.incarnation.matches(Regex("[1-9][0-9]{0,10}:(0|[1-9][0-9]{0,8})"))
    ) {
        return RegularDeliveryReceipt.STOP
    }
    val (owner, token) = session()
    if (owner != expected.uid || current() != expected ||
        !token.matches(Regex("[A-Za-z0-9._-]{16,4096}"))
    ) {
        return RegularDeliveryReceipt.STOP
    }
    val body = JSONObject().put("incarnation", visibility.incarnation).put("deliveryReceipt", 1)
    val (code, json) = exchange(visibility.path, token, body)
    if (current() != expected) return RegularDeliveryReceipt.STOP
    return decodeRegularDeliveryReceipt(code, json)
}
