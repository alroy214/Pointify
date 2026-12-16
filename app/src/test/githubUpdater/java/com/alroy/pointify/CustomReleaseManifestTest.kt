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

    @Test
    fun acceptsAnOptionalValidSha256Pin() {
        val sha = "e".repeat(64)
        val pinned = row("0.2.25").put("sha256", sha)
        assertEquals(sha, CustomReleaseManifest.parse(manifest(pinned), source).single().sha256)
    }

    @Test(expected = IOException::class)
    fun rejectsMalformedSha256Pin() {
        val invalid = row("0.2.25").put("sha256", "bad hash")
        CustomReleaseManifest.parse(manifest(invalid), source)
    }

    @Test
    fun previewSortsByBuildEvenWhenTwoReleasesShareTheSameBaseVersion() {
        val json = previewManifest(previewRow(710), previewRow(711))
        val releases = CustomReleaseManifest.parse(json, source, PREVIEW_UPDATE_PACKAGE)
        assertEquals(listOf(100711L, 100710L), releases.map { it.apkVersionCode })
        assertEquals("0.2.29-preview-711", releases.first().displayVersion)
    }

    @Test(expected = IOException::class)
    fun mainPackageCannotReadThePreviewManifest() {
        CustomReleaseManifest.parse(previewManifest(previewRow(710)), source, MAIN_UPDATE_PACKAGE)
    }

    @Test(expected = IOException::class)
    fun previewPackageCannotReadAMainManifest() {
        CustomReleaseManifest.parse(manifest(row("0.2.29")), source, PREVIEW_UPDATE_PACKAGE)
    }

    @Test(expected = IOException::class)
    fun previewRejectsAnApkWithoutADigest() {
        val unpinned = previewRow(710).apply { remove("sha256") }
        CustomReleaseManifest.parse(previewManifest(unpinned), source, PREVIEW_UPDATE_PACKAGE)
    }

    private fun previewManifest(vararg rows: JSONObject) =
        JSONObject(manifest(*rows)).put("packageName", PREVIEW_UPDATE_PACKAGE).toString()

    private fun previewRow(build: Int) = row("0.2.29")
        .put("versionName", "0.2.29-preview-$build")
        .put("versionCode", 100_000L + build)
        .put("sha256", "e".repeat(64))

    private fun manifest(vararg rows: JSONObject) =
        JSONObject().put("schema", 1).put("packageName", "com.alroy.pointify")
            .put("releases", JSONArray(rows.toList())).toString()

    private fun row(version: String) = JSONObject()
        .put("version", version)
        .put("downloadUrl", "https://example.org/pointify/Pointify.$version.apk")
        .put("bytes", 1024)
}
