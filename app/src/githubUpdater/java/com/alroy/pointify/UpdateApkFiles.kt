package com.alroy.pointify

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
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
        if ((!dir.isDirectory && !dir.mkdirs()) || dir.usableSpace < target.release.bytes) {
            throw IOException("Verification storage unavailable")
        }
        val temporary = File(dir, "candidate.apk")
        Files.deleteIfExists(temporary.toPath())
        try {
            ParcelFileDescriptor.AutoCloseInputStream(
                descriptor()
            ).use { input ->
                FileOutputStream(temporary).use { output ->
                    UpdateApkPolicy.copyExact(
                        input,
                        output,
                        target.release.bytes,
                        target.release.sha256
                    )
                    output.fd.sync()
                }
            }
            verifyPackage(temporary, target)
            verifySelection()
            Files.move(temporary.toPath(), ready.toPath(), ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temporary.toPath())
        }
    }

    @Suppress("DEPRECATION") // Int flags remain necessary for API 29–32.
    fun verifyPackage(apk: File, target: UpdateDownloadTarget) {
        val manager = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val installed = manager.getPackageInfo(context.packageName, flags).identity()
        val candidate = manager.getPackageArchiveInfo(apk.path, flags)?.identity()
        if (candidate == null ||
            !UpdateApkPolicy.matches(installed, candidate, target.release.displayVersion) ||
            target.release.apkVersionCode?.let { it != candidate.versionCode } == true
        ) {
            throw IOException("Update package, version or signer mismatch")
        }
    }

    private fun PackageInfo.identity() = UpdateApkIdentity(
        packageName.orEmpty(),
        versionName.orEmpty(),
        longVersionCode,
        signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet().orEmpty()
    )
}
