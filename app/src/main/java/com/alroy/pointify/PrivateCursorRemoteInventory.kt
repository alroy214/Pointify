package com.alroy.pointify

import java.nio.ByteBuffer
import java.util.UUID

/** This caller must come from the verified host, not from a local preference or backup bytes. */
internal class PrivateCursorRemoteInventory(
    val account: PrivateCursorAccount,
    val session: CloudBackupSession
)

/**
 * Reads from the already erasure-managed snapshots/current document. Never treats a legacy or
 * malformed backup as an empty profile list, and never writes or replaces a backup.
 */
internal suspend fun refreshPrivateCursorInventory(
    gateway: CloudBackupGateway,
    inventory: PrivateCursorInventory,
    binding: PrivateCursorRemoteInventory
): Boolean {
    val read = inventory.beginRead()
        ?.takeIf { gateway.isCurrent(binding.session) && it.account == binding.account }
        ?: return false
    val snapshot = gateway.review(binding.session)
    val scopes = if (snapshot == null) {
        emptySet()
    } else {
        decodePrivateCursorIndex(snapshot.bytes, binding.account)
    }
    return gateway.isCurrent(binding.session) && inventory.finishRead(read, scopes)
}

private const val PROFILE_INDEX_MAGIC = 0x50464931
private const val MAX_PROFILE_COUNT = 32
private const val UUID_BYTES = 16
private const val HEADER_BYTES = 16

/** The header is only an index. Full profile payload and migration are separate. */
internal fun decodePrivateCursorIndex(
    bytes: ByteArray,
    account: PrivateCursorAccount
): Set<PrivateCursorScope>? {
    val input = ByteBuffer.wrap(bytes).takeIf {
        bytes.size in HEADER_BYTES..MAX_CLOUD_BACKUP_BYTES &&
            it.int == PROFILE_INDEX_MAGIC && it.long == account.createdAtMillis
    } ?: return null
    return decodeScopes(input, account)
}

private fun decodeScopes(
    input: ByteBuffer,
    account: PrivateCursorAccount
): Set<PrivateCursorScope>? {
    val count = input.int
    if (count !in 0..MAX_PROFILE_COUNT || input.remaining() < count * UUID_BYTES) return null
    val scopes = List(count) {
        PrivateCursorScope(account.uid, account.createdAtMillis, UUID(input.long, input.long))
    }.toSet()
    return scopes.takeIf { it.size == count }
}
