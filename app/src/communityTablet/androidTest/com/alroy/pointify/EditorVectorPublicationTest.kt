package com.alroy.pointify

import com.alroy.pointify.community.LocalPublicationLink
import com.alroy.pointify.community.OwnPublication
import com.alroy.pointify.community.PublicationStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class EditorVectorPublicationTest {
    private val link = LocalPublicationLink("owner_1", "200:0", "studio:saved:original")
    private val row = OwnPublication(
        "owner_1",
        1,
        "Pointer",
        PublicationStatus.PUBLISHED,
        incarnation = "200:0"
    )

    @Test
    fun previousExactIncarnationDoesNotBecomeUnpublishedAfterEditing() {
        val known = StoredPublicationLink.Known(link)
        assertEquals(
            VectorEditorPublication.Published,
            vectorEditorPublication(known, row, link.revision, true)
        )
        assertEquals(
            VectorEditorPublication.PublishedWithLocalEdits,
            vectorEditorPublication(known, row, "studio:saved:edited", true)
        )
        assertEquals(
            VectorEditorPublication.HiddenWithLocalEdits,
            vectorEditorPublication(
                known,
                row.copy(status = PublicationStatus.HIDDEN),
                link.revision,
                false
            )
        )
    }

    @Test
    fun staleAndAmbiguousTransitionsNeverBecomeNewPublications() {
        val known = StoredPublicationLink.Known(link)
        for (serverRow in listOf(null, row.copy(id = "other_1"), row.copy(incarnation = "201:0"))) {
            assertEquals(
                VectorEditorPublication.NeedsVerification,
                vectorEditorPublication(known, serverRow, link.revision, true)
            )
        }
        assertEquals(
            VectorEditorPublication.NeedsVerification,
            vectorEditorPublication(StoredPublicationLink.Pending, null, link.revision, true)
        )
        assertEquals(
            VectorEditorPublication.NeedsVerification,
            vectorEditorPublication(StoredPublicationLink.Unverifiable, null, link.revision, true)
        )
        assertEquals(
            VectorEditorPublication.NotPublished,
            vectorEditorPublication(StoredPublicationLink.Missing, null, link.revision, true)
        )
    }
}
