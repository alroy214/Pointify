package com.alroy.pointify

import com.alroy.pointify.community.LocalPublicationLink
import com.alroy.pointify.community.OwnPublication
import com.alroy.pointify.community.PublicationStatus

internal sealed interface StoredPublicationLink {
    data object Missing : StoredPublicationLink
    data object Pending : StoredPublicationLink
    data object Unverifiable : StoredPublicationLink
    data class Known(val link: LocalPublicationLink) : StoredPublicationLink
}

internal enum class VectorEditorPublication {
    NotPublished,
    Published,
    Hidden,
    PublishedWithLocalEdits,
    HiddenWithLocalEdits,
    NeedsVerification
}

internal fun vectorEditorPublication(
    stored: StoredPublicationLink,
    actual: OwnPublication?,
    revision: String,
    exactSavedDesign: Boolean
): VectorEditorPublication {
    if (stored == StoredPublicationLink.Missing) return VectorEditorPublication.NotPublished
    val link = (stored as? StoredPublicationLink.Known)?.link
    val status = actual?.let { row -> link?.statusOf(row, link.revision) }
    val matches = exactSavedDesign && link?.revision == revision
    return when (status) {
        PublicationStatus.PUBLISHED -> if (matches) {
            VectorEditorPublication.Published
        } else {
            VectorEditorPublication.PublishedWithLocalEdits
        }
        PublicationStatus.HIDDEN -> if (matches) {
            VectorEditorPublication.Hidden
        } else {
            VectorEditorPublication.HiddenWithLocalEdits
        }
        PublicationStatus.DRAFT, null -> VectorEditorPublication.NeedsVerification
    }
}
