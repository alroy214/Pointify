package com.alroy.pointify

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest
import java.util.UUID

internal data class PrivateCursorAccount(val uid: String, val createdAtMillis: Long) {
    init {
        require(uid.isNotBlank() && createdAtMillis > 0L)
    }
}

/** The account-scoped ID stays on this installation and is not restored onto another device. */
internal class PrivateCursorInstallationProfiles(private val directory: File) {
    constructor(
        context: Context
    ) : this(File(context.noBackupFilesDir, "private-cursor-profile-ids"))

    /** Blocking disk I/O. Only call with an identity verified by the signed-in host. */
    fun defaultProfile(account: PrivateCursorAccount): PrivateCursorScope = synchronized(lock) {
        val file = profileFile(account)
        val id = if (file.existsWithBackup()) {
            file.readId()
        } else {
            newPrivateCursorProfileId().also { file.writeId(it) }
        }
        PrivateCursorScope(account.uid, account.createdAtMillis, id)
    }

    /** Read the previously generated default ID without creating one for an existing bank. */
    internal fun rememberedDefaultScope(account: PrivateCursorAccount): PrivateCursorScope? =
        synchronized(lock) {
            val file = profileFile(account)
            if (!file.existsWithBackup()) {
                null
            } else {
                PrivateCursorScope(account.uid, account.createdAtMillis, file.readId())
            }
        }

    /** The verified list must be for this exact account incarnation, not a cached previous sign-in. */
    fun rememberSelection(
        account: PrivateCursorAccount,
        selected: PrivateCursorScope,
        verifiedProfiles: Set<PrivateCursorScope>
    ): Boolean = synchronized(lock) {
        if (!account.owns(selected) || selected !in verifiedProfiles) return@synchronized false
        profileFile(account, selection = true).writeId(selected.profileId)
        true
    }

    /** A missing or unverified selection must not trigger a write or impersonate another profile. */
    fun restoreSelection(
        account: PrivateCursorAccount,
        verifiedProfiles: Set<PrivateCursorScope>
    ): PrivateCursorScope? = synchronized(lock) {
        val file = profileFile(account, selection = true)
        if (!file.existsWithBackup()) return@synchronized null
        val selected = PrivateCursorScope(account.uid, account.createdAtMillis, file.readId())
        selected.takeIf { it in verifiedProfiles }
    }

    internal fun rememberedScope(account: PrivateCursorAccount): PrivateCursorScope? =
        synchronized(lock) {
            val file = profileFile(account, selection = true)
            if (file.existsWithBackup()) {
                PrivateCursorScope(
                    account.uid,
                    account.createdAtMillis,
                    file.readId()
                )
            } else {
                null
            }
        }

    internal fun hasSelection(account: PrivateCursorAccount): Boolean = synchronized(lock) {
        profileFile(account, selection = true).existsWithBackup()
    }

    private fun PrivateCursorAccount.owns(scope: PrivateCursorScope): Boolean =
        uid == scope.accountUid && createdAtMillis == scope.accountCreatedAtMillis

    private fun profileFile(account: PrivateCursorAccount, selection: Boolean = false): File {
        check(directory.isDirectory || directory.mkdirs())
        val accountKey = account.storageKey()
        return File(directory, if (selection) "$accountKey.selection" else accountKey)
    }

    private fun File.existsWithBackup(): Boolean =
        exists() || File(parentFile, "$name.bak").exists()

    private fun File.readId(): UUID {
        val raw = AtomicFile(this).readFully().decodeToString()
        require(raw.startsWith("1|") && raw.length == STORED_ID_LENGTH)
        return UUID.fromString(raw.substring(2)).also { require("1|$it" == raw) }
    }

    private fun File.writeId(id: UUID) {
        val storage = AtomicFile(this)
        val output = storage.startWrite()
        try {
            output.write("1|$id".encodeToByteArray())
            storage.finishWrite(output)
        } catch (error: java.io.IOException) {
            storage.failWrite(output)
            throw error
        }
        check(readId() == id)
    }

    private fun PrivateCursorAccount.storageKey(): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("${uid.length}:$uid:$createdAtMillis".encodeToByteArray())
        return digest.joinToString("") { "%02x".format(it.toInt() and UNSIGNED_BYTE_MASK) }
    }

    private companion object {
        const val STORED_ID_LENGTH = 38
        const val UNSIGNED_BYTE_MASK = 0xff
        val lock = Any()
    }
}
