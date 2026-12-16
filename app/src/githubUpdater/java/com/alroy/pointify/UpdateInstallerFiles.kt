package com.alroy.pointify

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

/** No access outside the verified temporary update directory. */
class UpdateInstallerFiles : FileProvider()

internal object UpdateInstaller {
    // Cancellation or installer rejection may be retried from the same verified temporary APK.
    fun shouldDiscard(resultCode: Int, requestedKey: String?, currentKey: String): Boolean =
        resultCode == Activity.RESULT_OK && requestedKey == currentKey

    @Suppress("DEPRECATION") // The system Activity provides confirmation and an explicit result.
    fun intent(context: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.update-installer",
            apk
        )
        val request = Intent(Intent.ACTION_INSTALL_PACKAGE, uri).apply {
            clipData = ClipData.newRawUri("Pointify update", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra(Intent.EXTRA_RETURN_RESULT, true)
        }
        val installer = context.packageManager.resolveActivity(
            request,
            PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY
        )?.activityInfo ?: throw IOException("Android installer unavailable")
        return request.setClassName(installer.packageName, installer.name)
    }
}
