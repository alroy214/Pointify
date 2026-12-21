package com.alroy.pointify

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

internal class UpdateApkFiles(private val context: Context) {
    private val directory get() = File(context.cacheDir, "verified-updates")
    val ready get() = File(directory, "verified.apk")

    fun verifyTransfer(
        descriptor: () -> ParcelFileDescriptor,
        target: UpdateDownloadTarget,
        verifySelection: () -> Unit
    ) {
        val dir = directory
        val temporary = File(dir, "candidate.apk")
        updateStep(UpdateFailure.CACHE_PREPARE) {
            if ((!dir.isDirectory && !dir.mkdirs()) || dir.usableSpace < target.release.bytes) {
                throw UpdateFailed(UpdateFailure.CACHE_PREPARE)
            }
            Files.deleteIfExists(temporary.toPath())
        }
        try {
            updateStep(UpdateFailure.COPY) {
                ParcelFileDescriptor.AutoCloseInputStream(
                    updateStep(UpdateFailure.DESCRIPTOR_OPEN, descriptor)
                ).use { input ->
                    FileOutputStream(temporary).use { output ->
                        UpdateApkPolicy.copyExact(
                            input,
                            output,
                            target.release.bytes,
                            target.release.sha256
                        )
                        updateStep(UpdateFailure.CACHE_SYNC) { output.fd.sync() }
                    }
                }
            }
            verifyPackage(temporary, target)
            verifySelection()
            updateStep(UpdateFailure.CACHE_PROMOTE) {
                Files.move(temporary.toPath(), ready.toPath(), ATOMIC_MOVE)
            }
        } catch (failure: UpdateFailed) {
            try {
                updateStep(UpdateFailure.CLEANUP) { Files.deleteIfExists(temporary.toPath()) }
            } catch (_: UpdateFailed) {
                // Keep the original failure; the next attempt clears the temporary file.
            }
            throw failure
        }
    }

    @Suppress("DEPRECATION") // Int flags remain necessary for API 29–32.
    fun verifyPackage(apk: File, target: UpdateDownloadTarget) {
        val manager = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val installed = updateStep(UpdateFailure.ARCHIVE_READ) {
            manager.getPackageInfo(context.packageName, flags).identity()
        }
        val candidate = updateStep(UpdateFailure.ARCHIVE_READ) {
            manager.getPackageArchiveInfo(apk.path, flags)?.identity()
        } ?: throw UpdateFailed(UpdateFailure.ARCHIVE_READ)
        UpdateApkPolicy.mismatch(
            installed, candidate, target.release.displayVersion, target.release.apkVersionCode
        )?.let { throw UpdateFailed(it) }
    }

    private fun PackageInfo.identity() = UpdateApkIdentity(
        packageName.orEmpty(),
        versionName.orEmpty(),
        longVersionCode,
        signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet().orEmpty()
    )
}
