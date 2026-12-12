package com.alroy.pointify

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AppUpdateMetadataTest {
    @Test
    fun currentChannelMustMatchTagAndReleaseType() {
        val stable = release("v0.2.28")
        val preview = release("main-preview-v0.2.28", prerelease = true)

        assertNotNull(AppUpdateChecker.parseRelease(stable, AppReleaseChannel.STABLE))
        assertNull(AppUpdateChecker.parseRelease(stable, AppReleaseChannel.PREVIEW))
        assertNotNull(AppUpdateChecker.parseRelease(preview, AppReleaseChannel.PREVIEW))
        assertNull(AppUpdateChecker.parseRelease(preview, AppReleaseChannel.STABLE))
        assertNull(
            AppUpdateChecker.parseRelease(
                release("main-preview-v0.2.28"),
                AppReleaseChannel.PREVIEW
            )
        )
    }

    @Test
    fun pullRequestPreviewAndDraftAreNeverUpdates() {
        val pullRequest = release("pointify-pr-74-48341304399-1", prerelease = true)
        val draft = release("v0.2.28").put("draft", true)

        AppReleaseChannel.entries.forEach { channel ->
            assertNull(AppUpdateChecker.parseRelease(pullRequest, channel))
            assertNull(AppUpdateChecker.parseRelease(draft, channel))
        }
    }

    @Test
    fun forgedOrCrossChannelAssetUrlsAreRejected() {
        val urls = listOf(
            "https://example.org/Pointify.0.2.28.apk",
            "https://github.com/alroy214/Pointify/releases/download/main-preview-v0.2.28/$APK",
            "$RELEASE_BASE/v0.2.28/$APK?redirect=1"
        )
        urls.forEach { url ->
            val metadata = release("v0.2.28")
            metadata.getJSONArray("assets").getJSONObject(0).put("browser_download_url", url)
            assertNull(AppUpdateChecker.parseRelease(metadata, AppReleaseChannel.STABLE))
        }
    }

    @Test
    fun missingNonUploadedAndEmptyAssetsAreRejected() {
        val missing = release("v0.2.28").apply { remove("assets") }
        val notUploaded = release("v0.2.28").withAssetField("state", "new")
        val empty = release("v0.2.28").withAssetField("size", 0L)
        val wrongName = release("v0.2.28").withAssetField("name", "Pointify.preview.apk")

        listOf(missing, notUploaded, empty, wrongName).forEach { metadata ->
            assertNull(AppUpdateChecker.parseRelease(metadata, AppReleaseChannel.STABLE))
        }
    }

    @Test
    fun validAssetAfterMalformedEntriesReturnsBoundedPlainNotesAndSize() {
        val note = "<script>not executable</script>" + "x".repeat(13_000)
        val metadata = release("v0.2.28").put("body", note)
        val official = metadata.getJSONArray("assets").getJSONObject(0)
        metadata.put("assets", JSONArray().put(JSONObject.NULL).put("not an asset").put(official))

        val parsed =
            requireNotNull(AppUpdateChecker.parseRelease(metadata, AppReleaseChannel.STABLE))
        assertEquals("0.2.28", parsed.version.toString())
        assertEquals("Version notes", parsed.title)
        assertEquals(note.take(12_000), parsed.notes)
        assertEquals(123L, parsed.bytes)
    }

    @Test
    fun capturesSha256AndRejectsMalformedDigest() {
        val sha = "a".repeat(64)
        val valid = release("v0.2.28").withAssetField("digest", "sha256:$sha")
        val invalid = release("v0.2.28").withAssetField("digest", "sha256:broken")
        assertEquals(sha, AppUpdateChecker.parseRelease(valid, AppReleaseChannel.STABLE)?.sha256)
        assertNull(AppUpdateChecker.parseRelease(invalid, AppReleaseChannel.STABLE))
    }

    private fun release(tag: String, prerelease: Boolean = false): JSONObject = JSONObject()
        .put("tag_name", tag)
        .put("draft", false)
        .put("prerelease", prerelease)
        .put("name", "Version notes")
        .put(
            "assets",
            JSONArray().put(
                JSONObject()
                    .put("name", APK)
                    .put("browser_download_url", "$RELEASE_BASE/$tag/$APK")
                    .put("state", "uploaded")
                    .put("size", 123L)
            )
        )

    private fun JSONObject.withAssetField(name: String, value: Any): JSONObject = apply {
        getJSONArray("assets").getJSONObject(0).put(name, value)
    }

    private companion object {
        const val APK = "Pointify.0.2.28.apk"
        const val RELEASE_BASE = "https://github.com/alroy214/Pointify/releases/download"
    }
}
