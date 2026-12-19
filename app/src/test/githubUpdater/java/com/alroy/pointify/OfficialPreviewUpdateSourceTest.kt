package com.alroy.pointify

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficialPreviewUpdateSourceTest {
    private val tag = "pointify-pr-251-49696689198-1"
    private val root = "https://github.com/alroy214/Pointify/releases"
    private val digest = "a".repeat(64)

    @Test
    fun onlyThePreviewPackageUsesTheOfficialPreviewFeed() {
        assertTrue(
            OfficialPreviewUpdateSource.selected(PREVIEW_UPDATE_PACKAGE, AppReleaseChannel.PREVIEW)
        )
        assertFalse(
            OfficialPreviewUpdateSource.selected(MAIN_UPDATE_PACKAGE, AppReleaseChannel.PREVIEW)
        )
        assertFalse(
            OfficialPreviewUpdateSource.selected(PREVIEW_UPDATE_PACKAGE, AppReleaseChannel.CUSTOM)
        )
        assertFalse(
            OfficialPreviewUpdateSource.selected(PREVIEW_UPDATE_PACKAGE, AppReleaseChannel.STABLE)
        )
    }

    @Test
    fun matchingPreviewMetadataPreservesVersionAndDigest() {
        val release = OfficialPreviewUpdateSource.parse(manifest(row())).single()
        assertEquals(100782L, release.apkVersionCode)
        assertEquals(digest, release.sha256)
        assertEquals(
            "$root/download/$tag/Pointify.0.2.29.Preview.782.apk",
            release.customDownloadUrl
        )
    }

    @Test
    fun wrongPackageBuildAssetOrTagIsRejected() {
        assertThrows(IOException::class.java) {
            OfficialPreviewUpdateSource.parse(manifest(row(), MAIN_UPDATE_PACKAGE))
        }
        for (entry in listOf(
            row().put("versionCode", 100780),
            row().put("downloadUrl", "https://example.net/Pointify.0.2.29.Preview.782.apk"),
            row().put("releaseUrl", "$root/tag/main-preview-v0.2.29"),
            row().put("bytes", 70_000_000),
            row().put("sha256", "")
        )) {
            assertThrows(IOException::class.java) {
                OfficialPreviewUpdateSource.parse(manifest(entry))
            }
        }
    }

    private fun row() = JSONObject()
        .put("version", "0.2.29")
        .put("versionName", "0.2.29-preview-782")
        .put("versionCode", 100782)
        .put("downloadUrl", "$root/download/$tag/Pointify.0.2.29.Preview.782.apk")
        .put("releaseUrl", "$root/tag/$tag")
        .put("bytes", 6158810)
        .put("sha256", digest)

    private fun manifest(row: JSONObject, packageName: String = PREVIEW_UPDATE_PACKAGE) =
        JSONObject().put("schema", 1).put("packageName", packageName)
            .put("releases", JSONArray().put(row)).toString()
}
