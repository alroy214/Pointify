package com.alroy.pointify.community.firebase

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Device-local witness of a successful, exact Firebase Auth RPC. This is not
 * a credential, a server receipt, or evidence from a missing local session.
 * Files live outside Android auto-backup and are unguessable receipt keyed.
 */
internal class NativeSparkLocalAuthAcknowledgement(context: Context) {
    private val directory = File(context.noBackupFilesDir, "spark-erasure-auth-ack")

    suspend fun record(receipt: String): Boolean = withContext(Dispatchers.IO) {
        check(directory.isDirectory || directory.mkdir() || directory.isDirectory)
        val record = AtomicFile(file(receipt))
        val output = record.startWrite()
        try {
            output.write(MARKER)
            record.finishWrite(output)
        } catch (error: Exception) {
            record.failWrite(output)
            throw error
        }
        record.readFully().contentEquals(MARKER)
    }

    suspend fun contains(receipt: String): Boolean = withContext(Dispatchers.IO) {
        try {
            AtomicFile(file(receipt)).openRead().use { input -> input.read() == 1 && input.read() == -1 }
        } catch (_: FileNotFoundException) {
            false
        }
    }

    private fun file(receipt: String): File {
        require(RECEIPT.matches(receipt))
        val key = MessageDigest.getInstance("SHA-256")
            .digest(receipt.toByteArray(Charsets.US_ASCII))
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        return File(directory, key)
    }

    private companion object {
        val RECEIPT = Regex("[a-f0-9]{64}")
        val MARKER = byteArrayOf(1)
    }
}
