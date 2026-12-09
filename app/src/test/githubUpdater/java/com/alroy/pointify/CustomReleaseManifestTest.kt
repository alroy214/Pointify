package com.alroy.pointify

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class CustomReleaseManifestTest {
    private val source = "https://example.org/pointify/updates.json"

    @Test
    fun usesTheExplicitApkAndFallsBackToTheConfiguredManifestForDetails() {
        val release = CustomReleaseManifest.parse(
            manifest(row("0.2.24"), row("0.2.25")),
            source
        ).first()
        assertEquals(StableReleaseVersion.parse("0.2.25"), release.version)
        assertEquals(
            "https://example.org/pointify/Pointify.0.2.25.apk",
            release.downloadUrl(AppReleaseChannel.CUSTOM)
        )
        assertEquals(source, release.releaseUrl(AppReleaseChannel.CUSTOM))
    }

    @Test(expected = IOException::class)
    fun rejectsManifestForAnotherPackage() {
        val json = JSONObject(manifest(row("0.2.25"))).put("packageName", "com.example.other")
        CustomReleaseManifest.parse(json.toString(), source)
    }

    @Test(expected = IOException::class)
    fun rejectsDuplicateVersions() {
        CustomReleaseManifest.parse(manifest(row("0.2.25"), row("0.2.25")), source)
    }

    private fun manifest(vararg rows: JSONObject) =
        JSONObject().put("schema", 1).put("packageName", "com.alroy.pointify")
            .put("releases", JSONArray(rows.toList())).toString()

    private fun row(version: String) = JSONObject()
        .put("version", version)
        .put("downloadUrl", "https://example.org/pointify/Pointify.$version.apk")
        .put("bytes", 1024)
}
