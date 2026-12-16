package com.alroy.pointify.community

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertPublicationBoundaryTest {
    private val pointer = CommunityPointer("Arrow", -1, -16777216, 28.0, 1.5, 1.0, .5, .5)
    private val png = CommunityExpertMedia("image/png", 84, 84, .5, .5, 1, 0L, byteArrayOf(1, 2))
    private val gif = CommunityExpertMedia("image/gif", 84, 84, .5, .5, 6, 900L, byteArrayOf(3, 4))

    private fun draft(reviewed: CommunityExpertMedia?, consent: Boolean = true) = PublicationDraft(
        source = LocalPublicationSource("opaque-local-id", "Expert", reviewed),
        title = "private title", description = "private prompt",
        confirmedPublic = consent,
    )

    @Test fun noTrustedGatewayNeverStartsAnExpertWrite() = runBlocking {
        val transport = PublicationCoordinator(studio(png), vectorOnly)
        assertEquals(PublicationOutcome.ExpertPublicationUnavailable, transport.publish(1, draft(png)))
    }

    @Test fun onlyReviewedBytesReachTheTrustedGatewayAfterConsent() = runBlocking {
        val sent = mutableListOf<CommunityExpertMedia>()
        val gateway = TrustedExpertMediaPublication { slot, category, geometry, media ->
            assertEquals(1, slot)
            assertEquals(pointer, geometry)
            assertEquals(CommunityCategory.OTHER, category)
            sent += media
            "verified-owner-id"
        }
        for (media in listOf(png)) {
            val transport = PublicationCoordinator(studio(media), vectorOnly, gateway)
            assertEquals(PublicationOutcome.NeedsReview(1, null, TransferStage.RESOLVE),
                transport.publish(1, draft(null)))
            assertTrue(runCatching { transport.publish(1, draft(media, false)) }.isFailure)
            assertEquals(PublicationOutcome.Published("verified-owner-id"),
                transport.publish(1, draft(media)))
        }
        assertEquals(listOf(png), sent)
        val legacy = PublicationCoordinator(studio(gif), vectorOnly, gateway)
        assertEquals(PublicationOutcome.ImageNotAllowed, legacy.publish(1, draft(gif)))
        assertEquals(listOf(png), sent)
    }

    @Test fun changedTypedMediaOrImportedBytesCannotPublish() = runBlocking {
        val gateway = TrustedExpertMediaPublication { _, _, _, _ -> error("Must not publish") }
        val mismatch = PublicationCoordinator(studio(png), vectorOnly, gateway)
        assertEquals(PublicationOutcome.NeedsReview(1, null, TransferStage.RESOLVE),
            mismatch.publish(1, draft(gif)))
        val imported = PublicationCoordinator(studio(null, byteArrayOf(1)), vectorOnly, gateway)
        assertEquals(PublicationOutcome.ImageNotAllowed, imported.publish(1, draft(gif)))
    }

    @Test fun envelopeBindsOpaqueBytesAndFrameTiming() {
        val copy = gif.bytesCopy()
        copy[0] = 99
        assertFalse(copy.contentEquals(gif.bytesCopy()))
        assertTrue(runCatching {
            CommunityExpertMedia("image/gif", 84, 84, .5, .5, 6, 30L, ByteArray(1))
        }.isFailure)
        assertTrue(runCatching {
            CommunityDesignPayload(pointer.copy(x = .1), null, gif)
        }.isFailure)
    }

    @Test fun expertPublishRequiresLocalSaveBeforeAnyRemoteWrite() = runBlocking {
        val order = mutableListOf<String>()
        val gateway = TrustedExpertMediaPublication { _, _, _, _ ->
            order += "remote"
            "published"
        }
        val failed = PublicationCoordinator(studio(png, save = {
            order += "local-failed"
            error("Storage unavailable")
        }), vectorOnly, gateway)
        assertEquals(PublicationOutcome.NeedsReview(1, null, TransferStage.RESOLVE), failed.publish(1, draft(png)))
        assertEquals(listOf("local-failed"), order)
        val successful = PublicationCoordinator(studio(png, save = { order += "local-saved" }), vectorOnly, gateway)
        assertEquals(PublicationOutcome.Published("published"), successful.publish(1, draft(png)))
        assertEquals(listOf("local-failed", "local-saved", "remote"), order)
    }

    private fun studio(
        media: CommunityExpertMedia?,
        legacy: ByteArray? = null,
        save: () -> Unit = {},
    ) =
        object : CommunityStudioBridge {
            override suspend fun listSources() = emptyList<LocalPublicationSource>()
            override suspend fun resolveReviewedSource(sourceId: String) =
                CommunityDesignPayload(pointer, legacy, media)
            override suspend fun saveOwnExpertPublication(sourceId: String, payload: CommunityDesignPayload) = save()
            override suspend fun openValidatedPreview(design: DownloadedDesign) = Unit
        }

    private val vectorOnly = object : CommunityTransferRepository {
        override suspend fun createDraft(slot: Int, request: PublicationRequest, payload: CommunityDesignPayload): String =
            error("Expert must not create an Android Firestore draft")
        override suspend fun uploadDraftIcon(id: String, image: ByteArray) = error("Must not upload a legacy icon")
        override suspend fun publishDraft(id: String) = error("Must not publish a vector stub")
        override suspend fun hideOwnDesign(id: String) = Unit
        override suspend fun downloadPublished(id: String): DownloadedDesign = error("Unexpected download")
    }
}
