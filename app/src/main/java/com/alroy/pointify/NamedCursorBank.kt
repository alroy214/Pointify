package com.alroy.pointify

import com.alroy.pointify.core.StudioBackupFiles
import com.alroy.pointify.core.validateProfileName
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID

internal data class NamedCursorProfile(val id: UUID, val name: String, val archive: ByteArray)

/** Exact-name bounded v2 sidecar, independent of the v1 backup document and format. */
internal object NamedCursorBank {
    private const val MAGIC = 0x504e4231
    private const val MAX_PROFILES = 8

    fun read(bytes: ByteArray, account: PrivateCursorAccount): List<NamedCursorProfile> {
        require(bytes.size in 1..MAX_CLOUD_BACKUP_BYTES)
        return DataInputStream(bytes.inputStream()).use { data ->
            require(data.readInt() == MAGIC && data.readLong() == account.createdAtMillis)
            val count = data.readInt()
            require(count in 0..MAX_PROFILES)
            val profiles = List(count) { data.readProfile() }
            require(profiles.map { it.id }.distinct().size == count && data.read() == -1)
            profiles
        }
    }

    fun write(profiles: List<NamedCursorProfile>, account: PrivateCursorAccount): ByteArray {
        require(
            profiles.size <= MAX_PROFILES && profiles.map {
                it.id
            }.distinct().size == profiles.size
        )
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { data ->
            data.writeInt(MAGIC)
            data.writeLong(account.createdAtMillis)
            data.writeInt(profiles.size)
            profiles.forEach { data.writeProfile(it) }
        }
        return output.toByteArray()
    }

    private fun DataInputStream.readProfile(): NamedCursorProfile {
        val id = UUID(readLong(), readLong())
        val name = readUTF()
        require(name == validateProfileName(name))
        val size = readInt()
        require(size in 1..available())
        val payload = ByteArray(size).also(::readFully)
        payload.inputStream().use(StudioBackupFiles::read)
        return NamedCursorProfile(id, name, payload)
    }

    private fun DataOutputStream.writeProfile(profile: NamedCursorProfile) {
        require(profile.name == validateProfileName(profile.name))
        writeLong(profile.id.mostSignificantBits)
        writeLong(profile.id.leastSignificantBits)
        writeUTF(profile.name)
        require(profile.archive.isNotEmpty())
        if (size().toLong() + Int.SIZE_BYTES + profile.archive.size > MAX_CLOUD_BACKUP_BYTES) {
            throw CloudBackupTooLargeException()
        }
        writeInt(profile.archive.size)
        write(profile.archive)
    }
}
