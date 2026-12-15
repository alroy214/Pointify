package com.alroy.pointify.community

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalPublicationLinkTest {
    @Test
    fun reportsOnlyTheExactServerIncarnationAndLocalRevision() {
        val link = LocalPublicationLink("owner_1", "200:0", "studio:local:hash")
        val row = OwnPublication(
            "owner_1",
            1,
            "Pointer",
            PublicationStatus.PUBLISHED,
            incarnation = "200:0"
        )
        assertEquals(PublicationStatus.PUBLISHED, link.statusOf(row, link.revision))
        assertEquals(
            PublicationStatus.HIDDEN,
            link.statusOf(row.copy(status = PublicationStatus.HIDDEN), link.revision)
        )
        assertNull(link.statusOf(row.copy(id = "another_owner_1"), link.revision))
        assertNull(link.statusOf(row.copy(incarnation = "201:0"), link.revision))
        assertNull(link.statusOf(row.copy(incarnation = null), link.revision))
        assertNull(link.statusOf(row, "studio:duplicate:hash"))
        assertNull(link.statusOf(row, "studio:local:edited"))
    }
}
