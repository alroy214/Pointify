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
    constructor(context: Context) : this(File(context.noBackupFilesDir, "private-cursor-profile-ids"))

    /** Blocking disk I/O. Only call with an identity verified by the signed-in host. */
    fun defaultProfile(account: PrivateCursorAccount): PrivateCursorScope = synchronized(lock) {
        check(directory.isDirectory || directory.mkdirs())
        val file = File(directory, account.storageKey())
        val storage = AtomicFile(file)
        val id = if (file.exists() || File(directory, "${file.name}.bak").exists()) {
            val raw = storage.readFully().decodeToString()
            require(raw.startsWith("1|") && raw.length == 38)
            UUID.fromString(raw.substring(2)).also { require("1|$it" == raw) }
        } else {
            newPrivateCursorProfileId().also { generated ->
                val output = storage.startWrite()
                try {
                    output.write("1|$generated".encodeToByteArray())
                    storage.finishWrite(output)
                } catch (error: java.io.IOException) {
                    storage.failWrite(output)
                    throw error
                }
                check(storage.readFully().decodeToString() == "1|$generated")
            }
        }
        PrivateCursorScope(account.uid, account.createdAtMillis, id)
    }

    private fun PrivateCursorAccount.storageKey(): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("${uid.length}:$uid:$createdAtMillis".encodeToByteArray())
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private companion object {
        val lock = Any()
    }
}
