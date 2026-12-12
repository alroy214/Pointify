package com.alroy.pointify

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UpdateInstallerFilesTest {
    @Suppress("DEPRECATION") // API 29 test support.
    @Test
    fun installerGrantIsPrivateAndOnlyCoversTemporaryUpdateFiles() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val authority = "${context.packageName}.update-installer"
        val provider = requireNotNull(context.packageManager.resolveContentProvider(authority, 0))
        assertFalse(provider.exported)
        assertTrue(provider.grantUriPermissions)
        val packageInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        assertTrue(
            Manifest.permission.REQUEST_INSTALL_PACKAGES in
                packageInfo.requestedPermissions.orEmpty()
        )
        val dir = File(context.cacheDir, "verified-updates").apply { mkdirs() }
        val inside = File.createTempFile("installer", ".apk", dir)
        val outside = File.createTempFile("unshared", ".apk", context.cacheDir)
        try {
            val uri = FileProvider.getUriForFile(context, authority, inside)
            assertEquals(authority, uri.authority)
            assertEquals("content", uri.scheme)
            assertTrue(
                runCatching {
                    FileProvider.getUriForFile(context, authority, outside)
                }.isFailure
            )
        } finally {
            inside.delete()
            outside.delete()
        }
    }
}
