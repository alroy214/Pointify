package com.alroy.pointify.designer

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

internal const val EXPERT_IMPORT_PREFIX = ".expert-import-"
internal const val EXPERT_REMOVAL_PREFIX = ".expert-remove-"

/** Only called while the installer and native Expert work are idle under one owner. */
internal fun cleanupExpertStaging(parent: File) {
    parent.listFiles()?.filter {
        it.name.startsWith(EXPERT_IMPORT_PREFIX) || it.name.startsWith(EXPERT_REMOVAL_PREFIX)
    }?.forEach(::deleteExpertTree)
}

/** Never follow symlinks out of the private staging/removed tree. */
internal fun deleteExpertTree(file: File) {
    val root = file.toPath()
    if (!Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
    Files.walkFileTree(
        root,
        object : SimpleFileVisitor<Path>() {
            override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.deleteIfExists(path)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.deleteIfExists(dir)
                return FileVisitResult.CONTINUE
            }
        }
    )
}
