package com.alroy.pointify

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExpertSourceCreatorProofTest {
    private val source = "a".repeat(64)
    private val digest = "b".repeat(64)
    private val alias = "c".repeat(32)
    private val projection = "d".repeat(64)
    private val creator = "@lunar_otter_1234"

    private fun wire() = JSONObject()
        .put("publicationId", source)
        .put("sha256", digest)
        .put("alias", alias)
        .put("name", creator)

    @Test
    fun exactSourceResolvesAuthoritativeNameWithoutPreknownCreditAndUsesInternalLink() {
        val verified = decodeExpertSourceCreator(wire(), source, digest)
        assertEquals(creator, verified.name)
        assertEquals(alias, verified.alias)
        assertEquals(alias, PublicCreatorLink.alias(PublicCreatorLink.url(verified.alias)))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = expertSourceCreatorIntent(context, verified, source, digest)
        assertEquals(PublicCreatorLinkActivity::class.java.name, intent.component?.className)
        assertEquals(context.packageName, intent.component?.packageName)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(PublicCreatorLink.url(alias), intent.dataString)
        val mixedIntent = runCatching {
            expertSourceCreatorIntent(context, verified, projection, digest)
        }
        assertTrue(mixedIntent.isFailure)
    }

    @Test
    fun onlyExactCurrentPngCanResolveAndStaleProjectionCannotRetainIdentity() = runBlocking {
        var active: String? = projection
        var calls = 0
        val verified = decodeExpertSourceCreator(wire(), source, digest)

        suspend fun lookup(id: String, sha: String): ExpertSourceCreator {
            calls++
            assertEquals(source, id)
            assertEquals(digest, sha)
            return verified
        }

        suspend fun current(mime: String, id: String) =
            exactActiveExpertCreator(mime, id, digest, { active }, ::lookup)

        assertNull(current("image/gif", source))
        assertNull(current("image/png", "not-a-public-id"))
        assertEquals(0, calls)
        assertEquals(verified, current("image/png", source))
        active = null
        assertNull(current("image/png", source))
        assertEquals(1, calls)
        active = projection
        val stale = exactActiveExpertCreator("image/png", source, digest, { active }) { _, _ ->
            active = "e".repeat(64)
            verified
        }
        assertNull(stale)
        active = projection
        val mixed = exactActiveExpertCreator("image/png", source, digest, { active }) { _, _ ->
            verified.copy(digest = "e".repeat(64))
        }
        assertNull(mixed)
    }

    @Test
    fun exactPinnedPreviewGateDefaultsOff() {
        val origin = "https://pointify-expert-preview-backup.onrender.com"
        val flags = JSONObject()
            .put("enableExpertMedia", true)
            .put("enableExpertCreatorSourceAlias", true)
        assertTrue(expertCreatorSourceAliasRequested(flags, origin))
        assertFalse(expertCreatorSourceAliasRequested(JSONObject(), origin))
        val mediaOnly = JSONObject().put("enableExpertMedia", true)
        assertFalse(expertCreatorSourceAliasRequested(mediaOnly, origin))
        val aliasOnly = JSONObject().put("enableExpertCreatorSourceAlias", true)
        assertFalse(expertCreatorSourceAliasRequested(aliasOnly, origin))
        val stringFlag = JSONObject()
            .put("enableExpertMedia", true)
            .put("enableExpertCreatorSourceAlias", "true")
        assertFalse(expertCreatorSourceAliasRequested(stringFlag, origin))
        listOf(
            "",
            "http://pointify-expert-preview-backup.onrender.com",
            "$origin/",
            "$origin.evil.example"
        )
            .forEach { wrong -> assertFalse(expertCreatorSourceAliasRequested(flags, wrong)) }
    }

    @Test
    fun mixedOrUntrustedProofNeverOpensCreator() {
        val invalid = listOf(
            wire().put("publicationId", projection),
            wire().put("sha256", projection),
            wire().put("alias", "not-a-public-alias"),
            wire().put("alias", "C".repeat(32)),
            wire().put("name", "@different"),
            wire().put("name", "@lunar_otter_1234 "),
            wire().put("name", "lunar_otter_1234"),
            wire().put("ownerUid", "synthetic"),
            wire().apply { remove("alias") }
        )
        invalid.forEach { response ->
            val result = runCatching { decodeExpertSourceCreator(response, source, digest) }
            assertTrue(result.isFailure)
        }
    }
}
