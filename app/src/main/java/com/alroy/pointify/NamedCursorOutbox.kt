package com.alroy.pointify

import android.content.Context
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID

internal data class PendingNamedCursor(
    val id: UUID,
    val cursorId: String,
    val baseline: String?,
    val payload: ByteArray
)

/** Exact verified account-incarnation/profile files; never backed up or shared across owners. */
internal class NamedCursorOutbox(private val root: File) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "named-cursor-outbox"))

    fun add(
        scope: PrivateCursorScope,
        cursorId: String,
        baseline: String?,
        payload: ByteArray,
        authorized: () -> Boolean
    ) = synchronized(lock) {
        check(authorized() && !fence(scope.owner()).exists())
        require(payload.size in 1..MAX_CLOUD_BACKUP_BYTES)
        val leaf = leaf(scope)
        val queue = read(leaf)
        val predecessor = queue.lastOrNull { it.cursorId == cursorId }
        val operation = PendingNamedCursor(
            UUID.randomUUID(),
            cursorId,
            predecessor?.let { digestNamedPayload(it.payload) } ?: baseline,
            payload
        )
        write(leaf, queue + operation)
    }

    fun pending(scope: PrivateCursorScope): List<PendingNamedCursor> = synchronized(lock) {
        if (fence(scope.owner()).exists()) emptyList() else read(leaf(scope))
    }

    fun acknowledge(scope: PrivateCursorScope, id: UUID) = synchronized(lock) {
        if (fence(scope.owner()).exists()) return@synchronized
        val leaf = leaf(scope)
        val queue = read(leaf)
        if (queue.any { it.id == id }) write(leaf, queue.filterNot { it.id == id })
    }

    /** Publish the local fence before deleting bytes, so an in-flight save cannot repopulate them. */
    fun erase(account: PrivateCursorAccount): Boolean = synchronized(lock) {
        val fence = fence(account)
        try {
            check(root.isDirectory || root.mkdirs())
            check(fence.isFile || fence.createNewFile())
            val directory = File(root, account.outboxKey())
            !directory.exists() || directory.deleteRecursively()
        } catch (_: java.io.IOException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }

    private fun fence(account: PrivateCursorAccount) = File(root, account.outboxKey() + ".erased")

    private fun leaf(scope: PrivateCursorScope) =
        File(File(root, scope.owner().outboxKey()), scope.profileId.toString())

    private fun read(leaf: File): List<PendingNamedCursor> {
        if (!leaf.exists() &&
            !File(leaf.parentFile, leaf.name + ".bak").exists()
        ) {
            return emptyList()
        }
        return AtomicFile(leaf).openRead().use { raw ->
            require(raw.channel.size() in 1L..MAX_BYTES.toLong())
            DataInputStream(raw).use { input ->
                require(input.readInt() == MAGIC)
                val count = input.readInt()
                require(count in 1..MAX_OPERATIONS)
                List(count) { input.operation() }.also { require(input.read() == -1) }
            }
        }
    }

    private fun write(leaf: File, queue: List<PendingNamedCursor>) {
        val target = AtomicFile(leaf)
        if (queue.isEmpty()) {
            target.delete()
            return
        }
        require(queue.size <= MAX_OPERATIONS)
        val bytes = ByteArrayOutputStream().also { output ->
            DataOutputStream(output).use { data ->
                data.writeInt(MAGIC)
                data.writeInt(queue.size)
                queue.forEach { data.operation(it) }
            }
        }.toByteArray()
        require(bytes.size <= MAX_BYTES)
        val parent = checkNotNull(leaf.parentFile)
        check(parent.isDirectory || parent.mkdirs())
        val stream = target.startWrite()
        try {
            stream.write(bytes)
            target.finishWrite(stream)
        } catch (problem: java.io.IOException) {
            target.failWrite(stream)
            throw problem
        }
    }

    private fun DataInputStream.operation(): PendingNamedCursor {
        val id = UUID(readLong(), readLong())
        val cursor = readUTF()
        require(UUID.fromString(cursor).toString() == cursor)
        val baseline = readUTF().takeUnless(String::isEmpty)
        require(baseline == null || HEX.matches(baseline))
        val size = readInt()
        require(size in 1..MAX_CLOUD_BACKUP_BYTES && size <= available())
        return PendingNamedCursor(id, cursor, baseline, ByteArray(size).also(::readFully))
    }

    private fun DataOutputStream.operation(operation: PendingNamedCursor) {
        writeLong(operation.id.mostSignificantBits)
        writeLong(operation.id.leastSignificantBits)
        writeUTF(operation.cursorId)
        writeUTF(operation.baseline.orEmpty())
        val bytes = operation.payload
        require(size().toLong() + Int.SIZE_BYTES + bytes.size <= MAX_BYTES)
        writeInt(bytes.size)
        write(bytes)
    }

    private companion object {
        const val MAGIC = 0x504e4f31
        const val MAX_BYTES = 2 * 1024 * 1024
        const val MAX_OPERATIONS = 16
        val HEX = Regex("[a-f0-9]{64}")
        val lock = Any()
    }
}

private fun PrivateCursorScope.owner() = PrivateCursorAccount(accountUid, accountCreatedAtMillis)

private fun PrivateCursorAccount.outboxKey() =
    digestNamedPayload("${uid.length}:$uid:$createdAtMillis".encodeToByteArray())

internal fun digestNamedPayload(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
