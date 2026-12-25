package com.alroy.pointify

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExpertSourceAliasContractTest {
    private val source = "a".repeat(64)
    private val digest = "b".repeat(64)
    private val alias = "c".repeat(32)
    private val creator = "@pixel_otter_0260"

    private fun wire() = JSONObject()
        .put("publicationId", source)
        .put("sha256", digest)
        .put("alias", alias)
        .put("name", creator)

    @Test
    fun exactProofUsesExistingInternalRoute() {
        val verified = decodeExpertCreatorSourceAlias(wire(), source, digest, creator)
        assertEquals(alias, verified)
        assertEquals(alias, PublicCreatorLink.alias(PublicCreatorLink.url(verified)))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = expertCreatorOpenIntent(context, verified)
        assertEquals(PublicCreatorLinkActivity::class.java.name, intent.component?.className)
        assertEquals(context.packageName, intent.component?.packageName)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(PublicCreatorLink.url(alias), intent.dataString)
    }

    @Test
    fun sourceAliasGateRequiresBooleanOptInAndExactPinnedPreviewOrigin() {
        val origin = "https://pointify-expert-preview-backup.onrender.com"
        val flags = JSONObject().put("enableExpertMedia", true).put("enableExpertCreatorSourceAlias", true)
        assertTrue(expertCreatorSourceAliasRequested(flags, origin))
        assertFalse(expertCreatorSourceAliasRequested(JSONObject(), origin))
        assertFalse(expertCreatorSourceAliasRequested(JSONObject().put("enableExpertMedia", true), origin))
        val stringFlag = JSONObject().put("enableExpertMedia", true)
            .put("enableExpertCreatorSourceAlias", "true")
        assertFalse(expertCreatorSourceAliasRequested(stringFlag, origin))
        assertFalse(expertCreatorSourceAliasRequested(JSONObject().put("enableExpertCreatorSourceAlias", true), origin))
        listOf("", "http://pointify-expert-preview-backup.onrender.com", "$origin/", "$origin.evil.example")
            .forEach { wrong -> assertFalse(expertCreatorSourceAliasRequested(flags, wrong)) }
    }

    @Test
    fun ambiguousOrStaleProofCannotOpenCreator() {
        val invalid = listOf(
            wire().put("publicationId", "d".repeat(64)),
            wire().put("sha256", "d".repeat(64)),
            wire().put("alias", "not-a-public-alias"),
            wire().put("name", "@different"),
            wire().put("alias", "C".repeat(32)),
            wire().put("name", "@pixel_otter_0260 "),
            wire().put("ownerUid", "synthetic"),
            wire().apply { remove("alias") }
        )
        invalid.forEach { response ->
            assertTrue(
                runCatching {
                    decodeExpertCreatorSourceAlias(response, source, digest, creator)
                }.isFailure
            )
        }
    }
}
