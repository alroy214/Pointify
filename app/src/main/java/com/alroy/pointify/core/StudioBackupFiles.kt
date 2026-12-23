package com.alroy.pointify.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

private const val MAX_BACKUP_ENTRIES = 4096

internal data class StudioBackupArchive(
    val metadata: StudioBackup,
    val images: Map<String, ByteArray>
)

/** Bounded .pointify-backup, with v1 legacy and v2 recipe-bearing designs. */
internal object StudioBackupFiles {
    const val FILENAME = "Pointify.pointify-backup"
    private const val MAGIC = "PointifyBackup"
    private const val MAX_BYTES = 16 * 1024 * 1024
    private const val DIGEST_LENGTH = 32

    fun write(output: OutputStream, metadata: StudioBackup, imageBytes: (String) -> ByteArray) =
        write(output, metadata, imageBytes, MAX_BYTES) {
            IllegalArgumentException("Backup exceeds 16 MiB")
        }

    fun write(
        output: OutputStream,
        metadata: StudioBackup,
        imageBytes: (String) -> ByteArray,
        maxBytes: Int,
        tooLarge: () -> IllegalArgumentException
    ) {
        require(maxBytes in DIGEST_LENGTH + 1..MAX_BYTES)
        validate(metadata, metadata.linkedImageIds)
        val body = BoundedBuffer(maxBytes - DIGEST_LENGTH, tooLarge)
        val data = DataOutputStream(body)
        data.writeUTF(MAGIC)
        data.writeInt(metadata.version)
        require(
            metadata.saved.size <= MAX_BACKUP_ENTRIES &&
                metadata.favorites.size <= MAX_BACKUP_ENTRIES
        )
        data.writeInt(metadata.saved.size)
        metadata.saved.forEach { data.writePointer(it, metadata.version) }
        data.writeInt(metadata.favorites.size)
        metadata.favorites.sorted().forEach(data::writeUTF)
        data.writeSettings(metadata.settings)
        data.writeInt(metadata.linkedImageIds.size)
        val recipes = metadata.saved.recipeRecordsByImage()
        metadata.linkedImageIds.sorted().forEach { id ->
            val bytes = imageBytes(id)
            require(bytes.size in 1..MAX_POINTER_IMAGE_BYTES)
            require(recipes[id].orEmpty().all { it.matchesArchiveRaster(bytes) })
            data.writeUTF(id)
            data.writeInt(bytes.size)
            data.write(bytes)
        }
        data.flush()
        val payload = body.toByteArray()
        output.write(payload)
        output.write(sha256().digest(payload))
    }

    fun read(input: InputStream): StudioBackupArchive {
        val archive = BoundedBuffer(MAX_BYTES)
        input.copyTo(archive)
        val bytes = archive.toByteArray()
        require(bytes.size > DIGEST_LENGTH)
        val bodySize = bytes.size - DIGEST_LENGTH
        val calculated = sha256().apply { update(bytes, 0, bodySize) }.digest()
        require(MessageDigest.isEqual(calculated, bytes.copyOfRange(bodySize, bytes.size)))
        val data = DataInputStream(ByteArrayInputStream(bytes, 0, bodySize))
        require(data.readUTF() == MAGIC)
        val version = data.readInt()
        require(version in StudioBackups.LEGACY_VERSION..StudioBackups.VERSION)
        val saved = List(data.readCount()) { data.readPointer(version) }
        val favorites = List(data.readCount()) { data.readUTF() }
        require(favorites.distinct().size == favorites.size)
        val settings = data.readSettings()
        val images = data.readImages()
        require(data.read() == -1)
        val metadata =
            StudioBackup(version, saved, favorites.toSet(), settings, images.keys.toSet())
        validate(metadata, images.keys)
        require(
            saved.recipeRecordsByImage().all { (id, records) ->
                records.all { it.matchesArchiveRaster(images.getValue(id)) }
            }
        )
        return StudioBackupArchive(metadata, images)
    }

    private fun validate(backup: StudioBackup, imageIds: Set<String>) {
        require(
            StudioBackups.preflight(backup, StudioState(), imageIds) is StudioBackupPreflight.Ready
        )
    }

    private fun sha256(): MessageDigest = MessageDigest.getInstance("SHA-256")

    private class BoundedBuffer(
        private val limit: Int,
        private val tooLarge: () -> IllegalArgumentException = {
            IllegalArgumentException("Backup exceeds 16 MiB")
        }
    ) : ByteArrayOutputStream() {
        override fun write(value: Int) {
            if (size() >= limit) throw tooLarge()
            super.write(value)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (length > limit - size()) throw tooLarge()
            super.write(bytes, offset, length)
        }
    }
}

private fun DataOutputStream.writePointer(pointer: SavedPointer, version: Int) {
    writeUTF(pointer.id)
    writeUTF(pointer.name)
    val design = pointer.design
    writeUTF(design.shape.name)
    writeInt(design.fill)
    writeInt(design.outline)
    writeFloat(design.sizeDp)
    writeFloat(design.strokeDp)
    writeFloat(design.opacity)
    writeFloat(design.hotspotX)
    writeFloat(design.hotspotY)
    writeBoolean(design.imageId != null)
    design.imageId?.let(::writeUTF)
    writeFloat(design.defaultScale)
    writeBoolean(design.externalScaleOverride != null)
    design.externalScaleOverride?.let(::writeFloat)
    if (version >= StudioBackups.VERSION) writeRecipe(design.expertRecipe)
}

private fun DataInputStream.readPointer(version: Int): SavedPointer {
    val id = readUTF()
    val name = readUTF()
    val design = PointerDesign(
        shape = Shape.valueOf(readUTF()),
        fill = readInt(),
        outline = readInt(),
        sizeDp = readFloat(),
        strokeDp = readFloat(),
        opacity = readFloat(),
        hotspotX = readFloat(),
        hotspotY = readFloat(),
        imageId = if (readFlag()) readUTF() else null,
        defaultScale = readFloat(),
        externalScaleOverride = if (readFlag()) readFloat() else null
    )
    val recipe = if (version >= StudioBackups.VERSION) readRecipe(design.imageId) else null
    return SavedPointer(id, name, design.copy(expertRecipe = recipe))
}

private fun DataOutputStream.writeRecipe(recipe: RetainedExpertRecipe?) {
    writeBoolean(recipe != null)
    if (recipe != null) {
        writeUTF(recipe.rasterSha256)
        writeLong(recipe.seed)
        recipe.tokens.forEach(::writeLong)
    }
}

private fun DataInputStream.readRecipe(imageId: String?): RetainedExpertRecipe? =
    if (readFlag()) {
        RetainedExpertRecipe(requireNotNull(imageId), readUTF(), readLong(), List(12) { readLong() })
    } else {
        null
    }

private fun List<SavedPointer>.recipeRecordsByImage(): Map<String, List<RetainedExpertRecipe>> =
    mapNotNull { it.design.expertRecipe }.groupBy { it.imageId }

internal fun RetainedExpertRecipe.matchesArchiveRaster(bytes: ByteArray): Boolean =
    MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) } == rasterSha256

private fun DataOutputStream.writeSettings(settings: StudioBackupSettings) {
    writeUTF(settings.theme.name)
    writeBoolean(settings.dynamic)
    val appearance = settings.appearance
    listOf(appearance.accent, appearance.surface, appearance.foreground).forEach(::writeNullableInt)
    writeFloat(appearance.textScale)
    writeFloat(appearance.uiScale)
    writeBoolean(appearance.roundedPanels)
    writeBoolean(appearance.compact)
    writeBoolean(appearance.bottomNavigation)
    writeInt(settings.personalColors.size)
    settings.personalColors.forEach(::writeInt)
}

private fun DataInputStream.readSettings(): StudioBackupSettings = StudioBackupSettings(
    theme = ThemeMode.valueOf(readUTF()),
    dynamic = readFlag(),
    appearance = Appearance(
        accent = readNullableInt(),
        surface = readNullableInt(),
        foreground = readNullableInt(),
        textScale = readFloat(),
        uiScale = readFloat(),
        roundedPanels = readFlag(),
        compact = readFlag(),
        bottomNavigation = readFlag()
    ),
    personalColors = List(readCount(PointerLimits.MAX_PERSONAL_COLORS)) { readInt() }
)

private fun DataOutputStream.writeNullableInt(value: Int?) {
    writeBoolean(value != null)
    value?.let(::writeInt)
}

private fun DataInputStream.readNullableInt(): Int? = if (readFlag()) readInt() else null

private fun DataInputStream.readFlag(): Boolean = when (readUnsignedByte()) {
    0 -> false
    1 -> true
    else -> error("Invalid backup flag")
}

private fun DataInputStream.readCount(maximum: Int = MAX_BACKUP_ENTRIES): Int =
    readInt().also { require(it in 0..maximum) }

private fun DataInputStream.readImages(): Map<String, ByteArray> = buildMap {
    repeat(readCount()) {
        val id = readUTF()
        val size = readCount(MAX_POINTER_IMAGE_BYTES)
        require(size > 0 && size <= available() && id !in this)
        put(id, ByteArray(size).also(::readFully))
    }
}
