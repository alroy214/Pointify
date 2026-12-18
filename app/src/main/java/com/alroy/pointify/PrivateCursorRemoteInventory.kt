package com.alroy.pointify

import java.nio.ByteBuffer
import java.util.UUID

/** This caller must come from the verified host, not from a local preference or backup bytes. */
internal class PrivateCursorBackupBinding(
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
    binding: PrivateCursorBackupBinding
): Boolean {
    if (!gateway.isCurrent(binding.session)) return false
    val read = inventory.beginRead() ?: return false
    if (read.account != binding.account) return false
    val snapshot = gateway.review(binding.session)
    if (!gateway.isCurrent(binding.session)) return false
    val scopes = if (snapshot == null) {
        emptySet()
    } else {
        decodePrivateCursorIndex(snapshot.bytes, binding.account)
    }
    return inventory.finishRead(read, scopes)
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
    if (bytes.size !in HEADER_BYTES..MAX_CLOUD_BACKUP_BYTES) return null
    val input = ByteBuffer.wrap(bytes)
    if (input.int != PROFILE_INDEX_MAGIC || input.long != account.createdAtMillis) return null
    val count = input.int
    if (count !in 0..MAX_PROFILE_COUNT || input.remaining() < count * UUID_BYTES) return null
    val scopes = linkedSetOf<PrivateCursorScope>()
    repeat(count) {
        val id = UUID(input.long, input.long)
        if (!scopes.add(PrivateCursorScope(account.uid, account.createdAtMillis, id))) return null
    }
    return scopes
}
